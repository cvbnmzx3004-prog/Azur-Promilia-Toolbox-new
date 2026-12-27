package azptool;

import java.util.zip.CRC32;

/**
 * CRC32 配平：在不改变文件长度的前提下，把整段 CRC32 配回指定值。
 * 原理：CRC32 在 GF(2) 上是线性的，4 个自由字节对最终 CRC 的贡献是一个 32x32 线性映射，
 * 且只与「这 4 字节之后还有多少字节」有关 —— 所以可以直接解方程，不用扫大文件。
 */
public final class CrcFix {

    private static final int[] TABLE = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int c = i;
            for (int k = 0; k < 8; k++) c = (c >>> 1) ^ ((c & 1) != 0 ? 0xEDB88320 : 0);
            TABLE[i] = c;
        }
    }

    private static int adv(int state, int b) { return (state >>> 8) ^ TABLE[(state ^ b) & 0xFF]; }
    // 注意：state 可能带第 31 位，必须用无符号右移（Python 里是无界整数，右移不会做符号扩展）

    /** 32 列向量集合，表示一个 32x32 的 GF(2) 线性映射。 */
    private static final class M {
        final int[] cols;
        M(int[] c) { cols = c; }
        static M identity() { int[] c = new int[32]; for (int i = 0; i < 32; i++) c[i] = 1 << i; return new M(c); }
        int apply(int v) { int r = 0, i = 0; while (v != 0) { if ((v & 1) != 0) r ^= cols[i]; v >>>= 1; i++; } return r; }
        M mul(M o) { int[] c = new int[32]; for (int i = 0; i < 32; i++) c[i] = apply(o.cols[i]); return new M(c); }
        M pow(long n) {
            M r = identity(), b = this;
            while (n > 0) { if ((n & 1) != 0) r = r.mul(b); n >>= 1; if (n > 0) b = b.mul(b); }
            return r;
        }
    }

    private static final M T;
    private static final int[] BASE_COLS = new int[32];
    static {
        int[] t = new int[32];
        for (int i = 0; i < 32; i++) t[i] = adv(1 << i, 0);
        T = new M(t);
        for (int i = 0; i < 32; i++) {
            M m = T.pow(3 - (i / 8));
            BASE_COLS[i] = m.apply(TABLE[1 << (i % 8)]);
        }
    }

    private static long crc(byte[] data) {
        CRC32 c = new CRC32();
        c.update(data, 0, data.length);
        return c.getValue();
    }

    /** 32 元线性方程组求解（增广位放在 bit32，用 long 承载）。 */
    private static Integer solve(int[] matCols, int rhs) {
        long[] rows = new long[32];
        for (int r = 0; r < 32; r++) {
            long mask = 0;
            for (int col = 0; col < 32; col++) if (((matCols[col] >>> r) & 1) != 0) mask |= 1L << col;
            if (((rhs >>> r) & 1) != 0) mask |= 1L << 32;
            rows[r] = mask;
        }
        int[] where = new int[32];
        java.util.Arrays.fill(where, -1);
        int row = 0;
        for (int col = 0; col < 32; col++) {
            long bit = 1L << col;
            int piv = -1;
            for (int r = row; r < 32; r++) if ((rows[r] & bit) != 0) { piv = r; break; }
            if (piv < 0) continue;
            long tmp = rows[row]; rows[row] = rows[piv]; rows[piv] = tmp;
            long pivRow = rows[row];
            for (int r = 0; r < 32; r++) if (r != row && (rows[r] & bit) != 0) rows[r] ^= pivRow;
            where[col] = row;
            row++;
        }
        int x = 0;
        for (int col = 0; col < 32; col++) {
            int w = where[col];
            if (w >= 0 && ((rows[w] >>> 32) & 1) != 0) x |= 1 << col;
        }
        int chk = 0;
        for (int col = 0; col < 32; col++) if (((x >>> col) & 1) != 0) chk ^= matCols[col];
        return chk == rhs ? x : null;
    }

    /** 把 data[pos..pos+4) 设成某个值，使整块 crc32 == target。 */
    public static boolean patch(byte[] data, int target, int pos) {
        if (pos < 0 || pos + 4 > data.length) return false;
        int tailLen = data.length - pos - 4;
        M tt = T.pow(tailLen);
        int[] cols = new int[32];
        for (int i = 0; i < 32; i++) cols[i] = tt.apply(BASE_COLS[i]);

        byte[] saved = {data[pos], data[pos + 1], data[pos + 2], data[pos + 3]};
        data[pos] = 0; data[pos + 1] = 0; data[pos + 2] = 0; data[pos + 3] = 0;
        int z = (int) crc(data);
        System.arraycopy(saved, 0, data, pos, 4);
        int rhs = target ^ z;
        Integer x = solve(cols, rhs);
        if (x == null) return false;
        data[pos] = (byte) (x & 0xFF);
        data[pos + 1] = (byte) ((x >>> 8) & 0xFF);
        data[pos + 2] = (byte) ((x >>> 16) & 0xFF);
        data[pos + 3] = (byte) ((x >>> 24) & 0xFF);
        return (int) crc(data) == target;
    }

    public static int of(byte[] data) { return (int) crc(data); }
}
