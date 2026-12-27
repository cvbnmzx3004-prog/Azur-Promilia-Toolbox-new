package com.azp.defog.mapnav;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 把星图的 data/official/<id>-worldmap.json（xinaya 23 MB、7000 多个点）压成一个几百 KB 的文本点位文件 <id>.pts：
 * 只留「在哪（游戏坐标 x、z）、是什么（分类、名字、可捕捉奇波的名单）」，丢掉 raw / refs / source 这些几十 MB 的原始字段。
 * 流式读取，内存里只有一个点；输出格式（制表符分隔）：
 *
 *   AZPPTS 1
 *   map    xinaya
 *   source CN-PC-0.3.0.6-2160028-CBT3
 *   count  7167
 *   notemax 600
 *   license 点位数据来自「普罗米利亚星图」项目…
 *   C  <序号> <分类 key> <分类名> <大类 markerCategory> <个数>
 *   P  <分类序号> <x> <z> <名字> <说明>
 *
 * 坐标用游戏坐标（x、z），换成工具的世界坐标要用这张地图的 MapCal.fromGame，换算参数和定位用的是同一份。
 * 说明栏：可捕捉奇波是「冰灵偶 100%、冰灵仔 66.67%…」的概率串；其它点为空。
 * 以后做怪群热力图直接读这个文件（PointsFile）。只导出 inBounds 的点（在地图范围内的）。纯 Java。
 */
public final class PointsExport {

    private PointsExport() { }

    public static final String HEAD = "AZPPTS 1";

    /** 说明栏最长多少字。真实数据里最长的奇波名单 416 字；1.3.0022 之前是 160，会把长名单截掉后半（旧文件头里没有 notemax 这一行） */
    public static final int NOTE_MAX = 2000;       // 带时段 / 条件标记后名单更长

    public static final class Stats {
        public int points, skipped, categories;
        public String mapId = "", source = "";
        public String text() { return points + " 个点位，" + categories + " 个分类"; }
    }

    /**
     * 把 capture.entries 压成带标记的名单：「飞鳐〔昼·条件〕 75%」。
     * timeKeys：1 白天、2 夜晚、0 或空 = 全天；randomSourceField 以 conditionComplete 开头 = 完成条件后才用的刷新池。
     * 同名同标记只留最高概率。没有 entries 时返回空串（沿用 summary）。
     */
    private static String readEntries(JsonPull r) throws IOException {
        java.util.LinkedHashMap<String, Double> best = new java.util.LinkedHashMap<String, Double>();
        r.beginArray();
        while (r.hasNext()) {
            if (r.peek() != '{') { r.skipValue(); continue; }
            String name = "", src = "";
            boolean day = false, night = false, any = false;
            double prob = -1;
            r.beginObject();
            while (r.hasNext()) {
                String f = r.nextName();
                char t = r.peek();
                if (f.equals("kiboName") && t == '"') name = r.nextString();
                else if (f.equals("randomSourceField") && t == '"') src = r.nextString();
                else if (f.equals("probability") && t == '0') prob = r.nextDouble();
                else if (f.equals("timeKeys") && t == '[') {
                    r.beginArray();
                    while (r.hasNext()) {
                        if (r.peek() != '"') { r.skipValue(); continue; }
                        String k = r.nextString();
                        if (k.equals("1")) day = true; else if (k.equals("2")) night = true; else any = true;
                    }
                    r.endArray();
                } else r.skipValue();
            }
            r.endObject();
            if (name.isEmpty()) continue;
            String time = any || day == night ? "" : day ? "昼" : "夜";
            String cond = src.startsWith("conditionComplete") ? "条件" : "";
            String tag = time.isEmpty() ? cond : cond.isEmpty() ? time : time + "·" + cond;
            String key = tag.isEmpty() ? name : name + "〔" + tag + "〕";
            Double old = best.get(key);
            if (old == null || prob > old) best.put(key, prob);
        }
        r.endArray();
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Double> e : best.entrySet()) {
            if (b.length() > 0) b.append('、');
            b.append(e.getKey());
            if (e.getValue() >= 0) b.append(' ').append(fmt(e.getValue() * 100)).append('%');
        }
        return b.toString();
    }

    static String clean(String s, int max) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(Math.min(s.length(), max));
        for (int i = 0; i < s.length() && b.length() < max; i++) {
            char c = s.charAt(i);
            b.append(c == '\t' || c == '\n' || c == '\r' ? ' ' : c);
        }
        return b.toString().trim();
    }

    /**
     * 新版构建包点位文件：window.TCMapData.receive("tc-100000","<base64-gzip-json>")
     * 解开外层 JS/Base64/Gzip 后，复用流式点位导出逻辑。
     */
    public static Stats exportDesktopJs(InputStream js, Writer out, String licenseLine, String mapOverride) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = js.read(buf)) > 0) {
            if (raw.size() + n > 64 * 1024 * 1024) throw new IOException("新版点位 JS 文件超过 64 MB，拒绝读取");
            raw.write(buf, 0, n);
        }
        String text = new String(raw.toByteArray(), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("receive\\s*\\(\\s*\"[^\"]*\"\\s*,\\s*\"([A-Za-z0-9+/=]+)\"\\s*\\)").matcher(text);
        if (!m.find()) throw new IOException("新版点位文件中没有找到 TCMapData.receive 数据");
        byte[] compressed;
        try { compressed = Base64.getDecoder().decode(m.group(1)); }
        catch (IllegalArgumentException e) { throw new IOException("新版点位 Base64 数据损坏", e); }
        GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed));
        try {
            return export(gzip, out, licenseLine, mapOverride);
        } finally {
            try { gzip.close(); } catch (IOException ignored) { }
        }
    }

    public static Stats export(InputStream json, Writer out, String licenseLine) throws IOException {
        return export(json, out, licenseLine, null);
    }

    private static Stats export(InputStream json, Writer out, String licenseLine, String mapOverride) throws IOException {
        JsonPull r = new JsonPull(new InputStreamReader(json, StandardCharsets.UTF_8));
        Stats st = new Stats();
        List<String[]> cats = new ArrayList<String[]>();           // key, label, group, count
        Map<String, Integer> catIdx = new HashMap<String, Integer>();
        boolean[] hasCategoryList = new boolean[]{false};
        StringBuilder pts = new StringBuilder(1 << 20);
        r.beginObject();
        while (r.hasNext()) {
            String k = r.nextName();
            if (k.equals("mapId") && r.peek() == '"') st.mapId = r.nextString();
            else if (k.equals("sourceVersion") && r.peek() == '"') st.source = r.nextString();
            else if (k.equals("categories") && r.peek() == '[') {
                hasCategoryList[0] = true;
                r.beginArray();
                while (r.hasNext()) {
                    if (r.peek() != '{') { r.skipValue(); continue; }
                    String key = "", label = "", group = "";
                    String count = "0";
                    r.beginObject();
                    while (r.hasNext()) {
                        String f = r.nextName();
                        char t = r.peek();
                        if (f.equals("key") && t == '"') key = r.nextString();
                        else if (f.equals("label") && t == '"') label = r.nextString();
                        else if (f.equals("markerCategory") && t == '"') group = r.nextString();
                        else if (f.equals("count") && t == '0') count = String.valueOf((long) r.nextDouble());
                        else r.skipValue();
                    }
                    r.endObject();
                    if (!key.isEmpty() && !catIdx.containsKey(key)) {
                        catIdx.put(key, cats.size());
                        cats.add(new String[]{key, label, group, count});
                    }
                }
                r.endArray();
            } else if (k.equals("points") && r.peek() == '[') {
                r.beginArray();
                while (r.hasNext()) {
                    if (r.peek() != '{') { r.skipValue(); continue; }
                    String cat = "", name = "", label = "", group = "", summary = "";
                    boolean inBounds = true, haveX = false, haveZ = false;
                    double x = 0, z = 0;
                    r.beginObject();
                    while (r.hasNext()) {
                        String f = r.nextName();
                        char t = r.peek();
                        if (f.equals("category") && t == '"') cat = r.nextString();
                        else if (f.equals("categoryLabel") && t == '"') label = r.nextString();
                        else if (f.equals("markerCategory") && t == '"') group = r.nextString();
                        else if (f.equals("displayName") && t == '"') name = r.nextString();
                        else if (f.equals("inBounds") && t == 't') inBounds = r.nextBoolean();
                        else if (f.equals("xyz") && t == '[') {
                            r.beginArray();
                            int axis = 0;
                            while (r.hasNext()) {
                                if (r.peek() == '0') {
                                    double v = r.nextDouble();
                                    if (axis == 0) { x = v; haveX = true; }
                                    else if (axis == 2) { z = v; haveZ = true; }
                                } else r.skipValue();
                                axis++;
                            }
                            r.endArray();
                        } else if (f.equals("game") && t == '{') {
                            r.beginObject();
                            while (r.hasNext()) {
                                String g = r.nextName();
                                if (g.equals("x") && r.peek() == '0') { x = r.nextDouble(); haveX = true; }
                                else if (g.equals("z") && r.peek() == '0') { z = r.nextDouble(); haveZ = true; }
                                else r.skipValue();
                            }
                            r.endObject();
                        } else if (f.equals("capture") && t == '{') {
                            r.beginObject();
                            while (r.hasNext()) {
                                String g = r.nextName();
                                if (g.equals("summary") && r.peek() == '"') { String sm = r.nextString(); if (summary.isEmpty()) summary = sm; }
                                else if (g.equals("entries") && r.peek() == '[') { String t2 = readEntries(r); if (!t2.isEmpty()) summary = t2; }
                                else r.skipValue();
                            }
                            r.endObject();
                        } else r.skipValue();
                    }
                    r.endObject();
                    if (!inBounds || !haveX || !haveZ || cat.isEmpty()) { st.skipped++; continue; }
                    Integer ci = catIdx.get(cat);
                    if (ci == null) {                    // 点里出现了分类表里没有的分类：补上
                        ci = cats.size(); catIdx.put(cat, ci);
                        cats.add(new String[]{cat, label, group, "0"});
                    }
                    if (!hasCategoryList[0]) {
                        String[] c = cats.get(ci);
                        try { c[3] = String.valueOf(Long.parseLong(c[3]) + 1); } catch (NumberFormatException ignored) { c[3] = "1"; }
                    }
                    pts.append("P\t").append(ci).append('\t').append(fmt(x)).append('\t').append(fmt(z)).append('\t')
                       .append(clean(name, 80)).append('\t').append(clean(summary, NOTE_MAX)).append('\n');
                    st.points++;
                }
                r.endArray();
            } else r.skipValue();
        }
        r.endObject();
        if (mapOverride != null && !mapOverride.isEmpty()) st.mapId = mapOverride;
        st.categories = cats.size();
        out.write(HEAD + "\n");
        out.write("map\t" + clean(st.mapId, 40) + "\n");
        out.write("source\t" + clean(st.source, 80) + "\n");
        out.write("count\t" + st.points + "\n");
        out.write("notemax\t" + NOTE_MAX + "\n");
        if (licenseLine != null && !licenseLine.isEmpty()) out.write("license\t" + clean(licenseLine, 400) + "\n");
        for (int i = 0; i < cats.size(); i++) {
            String[] c = cats.get(i);
            out.write("C\t" + i + "\t" + clean(c[0], 60) + "\t" + clean(c[1], 40) + "\t" + clean(c[2], 40) + "\t" + c[3] + "\n");
        }
        out.write(pts.toString());
        out.flush();
        return st;
    }

    static String fmt(double v) {
        double r = Math.round(v * 100) / 100.0;
        return r == Math.rint(r) ? String.valueOf((long) r) : String.valueOf(r);
    }
}
