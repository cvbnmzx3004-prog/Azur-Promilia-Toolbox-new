package azptool;

import java.util.ArrayList;
import java.util.List;

/** 单文件引擎：扫描 / 打补丁 / 校验。 */
public final class Engine {

    public static final class SegResult {
        public int index, offset, size;
        public int components;
        public boolean rebuilt;
        public String error;
    }

    public static final class FileResult {
        public String name;
        public int size;
        public int segments, components, changedSegments;
        public List<SegResult> segs = new ArrayList<>();
        public String error;
        public byte[] patched;
        public boolean crcOk, sizeOk;
    }

    /** 扫描一个 .r：统计虚化组件数量（不改任何字节）。 */
    public static FileResult scan(byte[] data, String name) {
        FileResult r = new FileResult();
        r.name = name;
        r.size = data.length;
        List<int[]> segs = Segment.walk(data);
        r.segments = segs.size();
        for (int i = 0; i < segs.size(); i++) {
            int off = segs.get(i)[0], size = segs.get(i)[1];
            Segment s;
            try {
                s = Segment.parse(data, off, size);
            } catch (Exception e) {
                continue;
            }
            if (!contains(s.plain, "void_")) continue;
            List<int[]> comps = findComponents(s.plain);
            if (comps.isEmpty()) continue;
            SegResult sr = new SegResult();
            sr.index = i; sr.offset = off; sr.size = size; sr.components = comps.size();
            r.segs.add(sr);
            r.components += comps.size();
        }
        return r;
    }

    /** 打补丁：返回整份新文件内容（长度不变）。 */
    public static FileResult patch(byte[] data, String name) {
        FileResult r = scan(data, name);
        byte[] out = data.clone();
        for (SegResult sr : r.segs) {
            byte[] segOrig = Util.slice(data, sr.offset, sr.size);
            Segment s;
            try {
                s = Segment.parse(data, sr.offset, sr.size);
            } catch (Exception e) {
                sr.error = "解析失败: " + e.getMessage();
                continue;
            }
            byte[] plain = s.plain.clone();
            int changed = 0;
            for (int[] c : findComponents(plain)) {
                if (VoidComponent.apply(plain, c[0])) changed++;
            }
            boolean force = !s.blocksValid();      // 旧版本工具写坏的文件，整段强制重压
            if (changed == 0 && !force) { sr.rebuilt = true; continue; }
            byte[] rebuilt;
            try {
                rebuilt = s.rebuild(plain, 0, CrcFix.of(segOrig), force);
            } catch (Exception e) {
                sr.error = "重建失败: " + e.getMessage();
                continue;
            }
            if (rebuilt == null) { sr.error = "无法无损适配（塞不进原槽位）"; continue; }
            System.arraycopy(rebuilt, 0, out, sr.offset, sr.size);
            sr.rebuilt = true;
            r.changedSegments++;
        }
        r.patched = out;
        r.sizeOk = out.length == data.length;
        r.crcOk = CrcFix.of(out) == CrcFix.of(data);
        return r;
    }

    // ---------------- 关键词扫描（帧率等） ----------------

    public static final class KwHit {
        public int seg;
        public String key;
        public String ctx;
        public KwHit(int seg, String key, String ctx) { this.seg = seg; this.key = key; this.ctx = ctx; }
    }

    private static int indexOf(byte[] hay, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i + needle.length <= hay.length; i++) {
            for (int k = 0; k < needle.length; k++) if (hay[i + k] != needle[k]) continue outer;
            return i;
        }
        return -1;
    }

    /** 取匹配点前后可打印字符，作为上下文 */
    private static String ctxOf(byte[] b, int pos, int len) {
        int from = Math.max(0, pos - 48), to = Math.min(b.length, pos + len + 48);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            int c = b[i] & 0xFF;
            sb.append((c >= 32 && c < 127) ? (char) c : '.');
        }
        return sb.toString();
    }

    /** 逐段解密解压后，在明文里找关键词（不区分大小写）。 */
    public static List<KwHit> keywordScan(byte[] data, String[] keys, int maxPerFile) {
        List<KwHit> out = new ArrayList<>();
        List<int[]> segs = Segment.walk(data);
        byte[][] needles = new byte[keys.length][];
        for (int i = 0; i < keys.length; i++) needles[i] = keys[i].toLowerCase().getBytes();
        for (int i = 0; i < segs.size() && out.size() < maxPerFile; i++) {
            Segment s;
            try { s = Segment.parse(data, segs.get(i)[0], segs.get(i)[1]); }
            catch (Exception e) { continue; }
            byte[] lower = new byte[s.plain.length];
            for (int k = 0; k < s.plain.length; k++) {
                int c = s.plain[k] & 0xFF;
                lower[k] = (byte) ((c >= 'A' && c <= 'Z') ? (c + 32) : c);
            }
            for (int n = 0; n < needles.length; n++) {
                int p = indexOf(lower, needles[n], 0);
                while (p >= 0 && out.size() < maxPerFile) {
                    out.add(new KwHit(i, keys[n], ctxOf(s.plain, p, needles[n].length)));
                    p = indexOf(lower, needles[n], p + 1);
                }
            }
        }
        return out;
    }

    /** 在一个段的明文里找虚化组件，返回 {对象起始偏移}。 */
    public static List<int[]> findComponents(byte[] plain) {
        List<int[]> out = new ArrayList<>();
        SerializedFile sf;
        try {
            sf = SerializedFile.parse(plain);
        } catch (Exception e) {
            return out;
        }
        for (SerializedFile.Obj o : sf.objects) {
            if (sf.classOf(o) != 114) continue;
            if (!VoidComponent.looksLikeComponent(plain, (int) o.start, o.size)) continue;
            out.add(new int[]{(int) o.start});
        }
        return out;
    }

    static boolean contains(byte[] hay, String needle) {
        byte[] n = needle.getBytes();
        outer:
        for (int i = 0; i + n.length <= hay.length; i++) {
            for (int k = 0; k < n.length; k++) if (hay[i + k] != n[k]) continue outer;
            return true;
        }
        return false;
    }
}