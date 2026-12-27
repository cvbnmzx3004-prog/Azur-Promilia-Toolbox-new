package com.azp.defog.mapnav;

import java.io.IOException;
import java.io.Reader;

/**
 * 流式 JSON 读取器（Gson JsonReader 的精简版）：一次只在内存里放当前一个值，跳过的部分一个字符串都不分配。
 * 星图的点位文件有 20 多 MB，MapPack 里那个会把整棵树建出来的小解析器在手机上会撑爆内存，导入点位时只取要用的字段。
 * 够用即可：遇到明显的语法错误抛 IOException。纯 Java，没有 android 依赖。
 *
 * 用法（对象）：beginObject(); while (hasNext()) { String k = nextName(); … 取值或 skipValue() … } endObject();
 * 数组同理：beginArray(); while (hasNext()) { … } endArray();
 */
public final class JsonPull {

    private final Reader in;
    private final char[] buf = new char[16384];
    private int pos, lim;
    private boolean eof;
    private final StringBuilder sb = new StringBuilder(256);

    public JsonPull(Reader in) { this.in = in; }

    private int read() throws IOException {
        if (pos >= lim) {
            if (eof) return -1;
            lim = in.read(buf, 0, buf.length);
            pos = 0;
            if (lim <= 0) { eof = true; lim = 0; return -1; }
        }
        return buf[pos++];
    }

    private void unread() { pos--; }

    /** 下一个非空白字符（不含逗号冒号以外的分隔），已读出；-1 = 结束 */
    private int skipWs() throws IOException {
        for (;;) {
            int c = read();
            if (c < 0) return -1;
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\uFEFF') continue;
            return c;
        }
    }

    private void expect(char want) throws IOException {
        int c = skipWs();
        if (c != want) throw new IOException("JSON 格式不对：这里应该是 '" + want + "'，实际是 " + (c < 0 ? "文件结束" : "'" + (char) c + "'"));
    }

    public void beginObject() throws IOException { expect('{'); }
    public void endObject() throws IOException { expect('}'); }
    public void beginArray() throws IOException { expect('['); }
    public void endArray() throws IOException { expect(']'); }

    /** 容器里还有没有下一项（会吃掉项与项之间的逗号）；没有了就停在结束括号前，等 endObject / endArray */
    public boolean hasNext() throws IOException {
        int c = skipWs();
        if (c == ',') c = skipWs();
        if (c < 0) throw new IOException("JSON 提前结束");
        unread();
        return c != '}' && c != ']';
    }

    /** 下一个值的类型：'{' '[' '"' 't'（true / false）'n'（null）'0'（数字） */
    public char peek() throws IOException {
        int c = skipWs();
        if (c < 0) throw new IOException("JSON 提前结束");
        unread();
        if (c == '{' || c == '[' || c == '"' || c == 'n') return (char) c;
        if (c == 't' || c == 'f') return 't';
        return '0';
    }

    public String nextName() throws IOException {
        expect('"');
        String s = readString(true);
        expect(':');
        return s;
    }

    public String nextString() throws IOException {
        expect('"');
        return readString(true);
    }

    public double nextDouble() throws IOException {
        int c = skipWs();
        sb.setLength(0);
        while (c >= 0 && c != ',' && c != '}' && c != ']' && c != ' ' && c != '\n' && c != '\r' && c != '\t') {
            sb.append((char) c);
            c = read();
        }
        if (c >= 0) unread();
        try { return Double.parseDouble(sb.toString()); }
        catch (NumberFormatException e) { throw new IOException("JSON 里这里应该是数字：" + sb); }
    }

    public boolean nextBoolean() throws IOException {
        int c = skipWs();
        sb.setLength(0);
        while (c >= 0 && c != ',' && c != '}' && c != ']' && c != ' ' && c != '\n' && c != '\r' && c != '\t') { sb.append((char) c); c = read(); }
        if (c >= 0) unread();
        String t = sb.toString();
        if (t.equals("true")) return true;
        if (t.equals("false")) return false;
        throw new IOException("JSON 里这里应该是 true / false：" + t);
    }

    /** 跳过下一个值（对象 / 数组整个跳过；字符串不分配）。 */
    public void skipValue() throws IOException {
        int c = skipWs();
        if (c < 0) throw new IOException("JSON 提前结束");
        if (c == '"') { readString(false); return; }
        if (c == '{' || c == '[') {
            int d = 1;
            while (d > 0) {
                int x = read();
                if (x < 0) throw new IOException("JSON 提前结束");
                if (x == '"') readString(false);
                else if (x == '{' || x == '[') d++;
                else if (x == '}' || x == ']') d--;
            }
            return;
        }
        // true / false / null / 数字
        while (c >= 0 && c != ',' && c != '}' && c != ']') c = read();
        if (c >= 0) unread();
    }

    /** 已经读过开头的引号，读到结尾引号；keep = false 时不累积内容 */
    private String readString(boolean keep) throws IOException {
        if (keep) sb.setLength(0);
        for (;;) {
            int c = read();
            if (c < 0) throw new IOException("JSON 字符串没有结束");
            if (c == '"') break;
            if (c == '\\') {
                int e = read();
                switch (e) {
                    case 'n': c = '\n'; break;
                    case 't': c = '\t'; break;
                    case 'r': c = '\r'; break;
                    case 'b': c = '\b'; break;
                    case 'f': c = '\f'; break;
                    case 'u': {
                        int v = 0;
                        for (int i = 0; i < 4; i++) {
                            int h = Character.digit(read(), 16);
                            if (h < 0) throw new IOException("JSON \\u 转义不对");
                            v = v * 16 + h;
                        }
                        c = v; break;
                    }
                    default: c = e;
                }
            }
            if (keep) sb.append((char) c);
        }
        return keep ? sb.toString() : null;
    }
}
