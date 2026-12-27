package azptool;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

/**
 * 蛮啾的 MMap 表格容器（raw_streaming_package 里的 .r）。
 * 结构：前 4120 字节 = 4B 表数 + 若干(u32长度 + 名字 + u32偏移) + 4B语言数 + 语言表 + 4B填充，
 *       之后是 AES-CBC 密钥流派生的 XOR 掩码区。
 * 表里每一行是定长 int32 数组（stride 字节），主键在索引里列出。
 */
public final class MmapTable {

    private static final byte[] KEY = hex("c622794f63860f3c6e18132e2f08892aff235ae89110595c1f1e3092c81cf297");
    private static final byte[] IV = hex("9774562a1898c9f71b4a3a0af29edfeb");
    public static final int HEADER = 4120;

    private MmapTable() { }

    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    /** 前 4120 字节解出 4096 字节密钥流 */
    private static byte[] keystream(byte[] raw) throws Exception {
        javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding");
        c.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(KEY, "AES"),
                new javax.crypto.spec.IvParameterSpec(IV));
        byte[] src = new byte[HEADER - 8];
        System.arraycopy(raw, 8, src, 0, src.length);
        byte[] out = c.doFinal(src);
        int pad = out[out.length - 1] & 0xFF;
        if (pad < 1 || pad > 16) throw new IllegalStateException("padding 不对，可能不是表格文件");
        for (int i = out.length - pad; i < out.length; i++)
            if ((out[i] & 0xFF) != pad) throw new IllegalStateException("padding 校验失败");
        byte[] ks = new byte[4096];
        System.arraycopy(out, 0, ks, 0, 4096);
        return ks;
    }

    public static boolean looksLikeTable(byte[] raw) {
        try { keystream(raw); return true; } catch (Throwable t) { return false; }
    }

    public static byte[] decode(byte[] raw) throws Exception {
        byte[] ks = keystream(raw);
        int n = raw.length;
        byte[] out = new byte[n - HEADER];
        int pos = HEADER, op = 0;
        while (pos < n) {
            int page = pos >>> 12;
            int inPage = pos & 0xFFF;
            int take = Math.min(0x1000 - inPage, n - pos);
            int kstart = ((ks[page & 0xFF] & 0xFF) + inPage) & 0xFFF;
            for (int i = 0; i < take; i++) {
                int k = ks[(kstart + i) & 0xFFF];
                out[op + i] = (byte) (raw[pos + i] ^ k);
            }
            pos += take;
            op += take;
        }
        return out;
    }

    /** 只解码一段：header 是文件前 4120 字节，chunk 是 absPos 处的原始字节 */
    public static byte[] decodeAt(byte[] header, byte[] chunk, long absPos) throws Exception {
        byte[] ks = keystream(header);
        byte[] out = new byte[chunk.length];
        long p = absPos;
        int i = 0;
        while (i < chunk.length) {
            int page = (int) ((p >>> 12) & 0xFF);
            int inPage = (int) (p & 0xFFF);
            int take = Math.min(0x1000 - inPage, chunk.length - i);
            int kstart = ((ks[page] & 0xFF) + inPage) & 0xFFF;
            for (int k = 0; k < take; k++) out[i + k] = (byte) (chunk[i + k] ^ ks[(kstart + k) & 0xFFF]);
            i += take;
            p += take;
        }
        return out;
    }

    public static byte[] encode(byte[] plain, byte[] original) throws Exception {
        byte[] ks = keystream(original);
        byte[] out = new byte[HEADER + plain.length];
        System.arraycopy(original, 0, out, 0, HEADER);
        int pos = HEADER, ip = 0;
        int total = out.length;
        while (pos < total) {
            int page = pos >>> 12;
            int inPage = pos & 0xFFF;
            int take = Math.min(0x1000 - inPage, total - pos);
            int kstart = ((ks[page & 0xFF] & 0xFF) + inPage) & 0xFFF;
            for (int i = 0; i < take; i++) {
                int k = ks[(kstart + i) & 0xFFF];
                out[pos + i] = (byte) (plain[ip + i] ^ k);
            }
            pos += take;
            ip += take;
        }
        return out;
    }

    // ---------------- 索引 ----------------

    public static final class Index {
        public final Map<String, Integer> tables = new LinkedHashMap<>();
        public int endPos;
        public final List<int[]> entries = new ArrayList<>();   // {start, end}
    }

    private static int u32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    private static void putU32(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >>> 8); b[o + 2] = (byte) (v >>> 16); b[o + 3] = (byte) (v >>> 24);
    }

    public static Index index(byte[] plain) {
        Index ix = new Index();
        int pos = 0;
        int cnt = u32(plain, pos); pos += 4;
        for (int i = 0; i < cnt; i++) {
            int start = pos;
            int sz = u32(plain, pos); pos += 4;
            String name = new String(plain, pos, sz, java.nio.charset.StandardCharsets.UTF_8);
            pos += sz;
            int off = u32(plain, pos); pos += 4;
            ix.tables.put(name, off);
            ix.entries.add(new int[]{start, pos});
        }
        ix.endPos = pos;
        return ix;
    }

    // ---------------- 表行 ----------------

    public static final class Table {
        public int stride;      // 每行字节
        public int[] pks;       // 主键（行 id）
        public int dataOffset;  // 第一行在 plain 里的偏移
        public int columns() { return stride / 4; }
    }

    public static Table table(byte[] plain, Index ix, String name) {
        Integer off = ix.tables.get(name);
        if (off == null) return null;
        int tStart = off - HEADER + 4;
        if (tStart < 0 || tStart + 44 > plain.length) return null;
        // 表头：>>6I 在 tStart+8，只取后 4 个（+16/+20/+24/+28）
        long lens = 0;
        for (int i = 0; i < 4; i++) {
            int o = tStart + 16 + i * 4;
            long v = ((long) (plain[o] & 0xFF) << 24)
                    | ((long) (plain[o + 1] & 0xFF) << 16)
                    | ((long) (plain[o + 2] & 0xFF) << 8)
                    | (plain[o + 3] & 0xFF);
            lens += v;
        }
        int s = (int) (tStart + 36 + lens);
        if (s + 8 > plain.length) return null;
        Table t = new Table();
        t.stride = u32(plain, s);
        int isz = u32(plain, s + 4);
        if (t.stride <= 0 || t.stride % 4 != 0 || isz < 0 || s + 8 + isz > plain.length) return null;
        t.pks = new int[isz / 4];
        for (int i = 0; i < t.pks.length; i++) t.pks[i] = u32(plain, s + 8 + i * 4);
        t.dataOffset = s + 8 + isz;
        return t;
    }

    /** 在“从某偏移开始的一段明文”里解析表头（用于只读文件局部区域） */
    public static Table tableAt(byte[] slice, int tableOffRel) {
        int tStart = tableOffRel + 4;
        if (tStart < 0 || tStart + 44 > slice.length) return null;
        long lens = 0;
        for (int i = 0; i < 4; i++) {
            int o = tStart + 16 + i * 4;
            long v = ((long) (slice[o] & 0xFF) << 24) | ((long) (slice[o + 1] & 0xFF) << 16)
                    | ((long) (slice[o + 2] & 0xFF) << 8) | (slice[o + 3] & 0xFF);
            lens += v;
        }
        int s = (int) (tStart + 36 + lens);
        if (s + 8 > slice.length) return null;
        Table t = new Table();
        t.stride = u32(slice, s);
        int isz = u32(slice, s + 4);
        if (t.stride <= 0 || t.stride % 4 != 0 || isz < 0 || s + 8 + isz > slice.length) return null;
        t.pks = new int[isz / 4];
        for (int i = 0; i < t.pks.length; i++) t.pks[i] = u32(slice, s + 8 + i * 4);
        t.dataOffset = s + 8 + isz;
        return t;
    }

    /** 从“明文切片”里读某行某列 */
    public static int getAt(byte[] slice, Table t, int rowIdx, int col) {
        int o = t.dataOffset + rowIdx * t.stride + col * 4;
        if (o < 0 || o + 4 > slice.length) return -1;
        return u32(slice, o);
    }

    public static int rowIndex(Table t, int pk) {
        for (int i = 0; i < t.pks.length; i++) if (t.pks[i] == pk) return i;
        return -1;
    }

    public static int get(byte[] plain, Table t, int pk, int col) {
        int i = rowIndex(t, pk);
        if (i < 0) return -1;
        return u32(plain, t.dataOffset + i * t.stride + col * 4);
    }

    public static boolean set(byte[] plain, Table t, int pk, int col, int val) {
        int i = rowIndex(t, pk);
        if (i < 0) return false;
        putU32(plain, t.dataOffset + i * t.stride + col * 4, val);
        return true;
    }

    // ---------------- CRC 配平 ----------------

    /** 用完整个文件的 CRC 必须与原始一致：置换索引里相邻 entry 的字节，解 32 位方程。 */
    public static byte[] balanceCrc(byte[] plain, byte[] original, int maxPairs) throws Exception {
        CRC32 c = new CRC32();
        byte[] tmp = encode(plain, original);
        c.update(tmp);
        long want = (c.getValue() ^ crcOf(original)) & 0xFFFFFFFFL;
        if (want == 0) return tmp;

        Index ix = index(plain);
        List<int[]> swaps = new ArrayList<>();
        int n = Math.min(maxPairs, ix.entries.size() - 1);
        for (int i = 0; i + 1 < n; i += 2) {
            int a = ix.entries.get(i)[0];
            int m = ix.entries.get(i)[1];
            int b = ix.entries.get(i + 1)[1];
            swaps.add(new int[]{a, m, b});
        }
        long base = crcOf(tmp);
        long[] cols = new long[swaps.size()];
        for (int i = 0; i < swaps.size(); i++) {
            int a = swaps.get(i)[0], m = swaps.get(i)[1], b = swaps.get(i)[2];
            int len1 = m - a, len2 = b - m;
            // 明文层面的交换结果
            byte[] na = new byte[b - a];
            System.arraycopy(plain, m, na, 0, len2);
            System.arraycopy(plain, a, na, len2, len1);
            // 把“明文差值”XOR 到已编码数据上（等价于重新编码交换后的明文），再测 CRC
            byte[] saved = new byte[b - a];
            System.arraycopy(tmp, HEADER + a, saved, 0, b - a);
            for (int k = 0; k < b - a; k++)
                tmp[HEADER + a + k] ^= (byte) (plain[a + k] ^ na[k]);
            cols[i] = (crcOf(tmp) ^ base) & 0xFFFFFFFFL;
            System.arraycopy(saved, 0, tmp, HEADER + a, b - a);
        }
        long[] sol = solve(cols, want);
        int used = 0;
        for (int i = 0; i < swaps.size(); i++) {
            if (!bit(sol, i)) continue;
            int a = swaps.get(i)[0], m = swaps.get(i)[1], b = swaps.get(i)[2];
            int len1 = m - a, len2 = b - m;
            byte[] na = new byte[b - a];
            System.arraycopy(plain, m, na, 0, len2);
            System.arraycopy(plain, a, na, len2, len1);
            System.arraycopy(na, 0, plain, a, b - a);
            used++;
        }
        byte[] out = encode(plain, original);
        if (crcOf(out) != crcOf(original)) throw new IllegalStateException("CRC 配平失败");
        return out;
    }

    private static long crcOf(byte[] b) {
        CRC32 c = new CRC32();
        c.update(b, 0, b.length);
        return c.getValue() & 0xFFFFFFFFL;
    }

    /** 掩码用两个 long 表示（列数可能超过 64，1L&lt;&lt;i 会回绕） */
    private static boolean bit(long[] mask, int i) {
        return i < 64 ? ((mask[0] >>> i) & 1L) != 0 : ((mask[1] >>> (i - 64)) & 1L) != 0;
    }

    private static long[] solve(long[] cols, long want) {
        long[] bv = new long[64];
        long[] bmL = new long[64];
        long[] bmH = new long[64];
        boolean[] has = new boolean[64];
        for (int i = 0; i < cols.length; i++) {
            long v = cols[i] & 0xFFFFFFFFL;
            long ml = i < 64 ? (1L << i) : 0L;
            long mh = i < 64 ? 0L : (1L << (i - 64));
            while (v != 0) {
                int p = 63 - Long.numberOfLeadingZeros(v);
                if (!has[p]) { has[p] = true; bv[p] = v; bmL[p] = ml; bmH[p] = mh; break; }
                v ^= bv[p]; ml ^= bmL[p]; mh ^= bmH[p];
            }
        }
        long sl = 0, sh = 0;
        long v = want & 0xFFFFFFFFL;
        while (v != 0) {
            int p = 63 - Long.numberOfLeadingZeros(v);
            if (!has[p]) throw new IllegalStateException("CRC 无解");
            v ^= bv[p]; sl ^= bmL[p]; sh ^= bmH[p];
        }
        return new long[]{sl, sh};
    }
}