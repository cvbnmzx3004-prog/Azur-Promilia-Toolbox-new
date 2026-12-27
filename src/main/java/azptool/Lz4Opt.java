package azptool;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** LZ4 最优解析（DP），目标是压得比贪心更狠，逼近/超过 lz4hc level 12。 */
public final class Lz4Opt {
    private Lz4Opt() {}

    private static int hash4(byte[] s, int p) {
        int v = (s[p] & 0xFF) | ((s[p + 1] & 0xFF) << 8) | ((s[p + 2] & 0xFF) << 16) | ((s[p + 3] & 0xFF) << 24);
        return ((v * 0x9E3779B1) >>> 16) & 0xFFFF;
    }

    private static int extCost(int len, int minLen) {
        int ml = len - minLen;
        if (ml < 15) return 0;
        return 1 + (ml - 15) / 255;
    }

    public static byte[] compress(byte[] src, int off, int len, int depth) {
        if (len < 13) return Lz4Block.compress(src, off, len, 0);
        int n = len;
        int[] mlen = new int[n];
        int[] moff = new int[n];
        int[] mlen2 = new int[n];
        int[] moff2 = new int[n];
        int[] mlen3 = new int[n];
        int[] moff3 = new int[n];
        int[] htab = new int[1 << 16];
        Arrays.fill(htab, -1);
        int[] chain = new int[n];
        Arrays.fill(chain, -1);
        int matchlimit = off + n - 5;

        for (int i = off; i < off + n - 4; i++) {
            int h = hash4(src, i);
            int c = htab[h];
            chain[i - off] = c;
            htab[h] = i;
            int b1 = 0, o1 = 0, b2 = 0, o2 = 0, b3 = 0, o3 = 0, tries = 0;
            while (c >= off && tries < depth && (i - c) <= 65535) {
                if (src[c] == src[i] && src[c + 1] == src[i + 1] && src[c + 2] == src[i + 2] && src[c + 3] == src[i + 3]) {
                    int l = 4;
                    while (i + l < matchlimit && src[c + l] == src[i + l]) l++;
                    int o = i - c;
                    if (l > b1) { b3 = b2; o3 = o2; b2 = b1; o2 = o1; b1 = l; o1 = o; }
                    else if (o != o1 && l > b2) { b3 = b2; o3 = o2; b2 = l; o2 = o; }
                    else if (o != o1 && o != o2 && l > b3) { b3 = l; o3 = o; }
                    if (l >= 512) break;
                }
                c = chain[c - off];
                tries++;
            }
            register(mlen, moff, i - off, b1, o1, src, off, i);
            register(mlen2, moff2, i - off, b2, o2, src, off, i);
            register(mlen3, moff3, i - off, b3, o3, src, off, i);
        }

        final int INF = Integer.MAX_VALUE / 4;
        int[] dp = new int[n + 1];
        Arrays.fill(dp, INF);
        int[] clen = new int[n + 1];
        int[] coff = new int[n + 1];
        dp[0] = 0;
        for (int i = 0; i < n; i++) {
            if (dp[i] >= INF) continue;
            if (dp[i] + 1 < dp[i + 1]) { dp[i + 1] = dp[i] + 1; clen[i + 1] = 0; }
            relaxAll(dp, clen, coff, i, mlen[i], moff[i], n);
            relaxAll(dp, clen, coff, i, mlen2[i], moff2[i], n);
            relaxAll(dp, clen, coff, i, mlen3[i], moff3[i], n);
        }

        // 回溯
        List<int[]> ops = new ArrayList<>(); // {type(0=literal,1=match), pos, len, off}
        int p = n;
        while (p > 0) {
            int l = clen[p];
            if (l == 0) { ops.add(new int[]{0, p - 1, 1, 0}); p -= 1; }
            else { ops.add(new int[]{1, p - l, l, coff[p]}); p -= l; }
        }
        java.util.Collections.reverse(ops);

        // 合并相邻 literal 并输出
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        int i = 0;
        while (i < ops.size()) {
            if (ops.get(i)[0] == 0) {
                int start = ops.get(i)[1], total = 0;
                while (i < ops.size() && ops.get(i)[0] == 0) { total += 1; i++; }
                // 这里可能后面跟 match
                if (i < ops.size()) {
                    int[] m = ops.get(i);
                    emitSeq(bos, src, off + start, total, m[3], m[2]);
                    i++;
                } else {
                    byte[] tail = new byte[total];
                    System.arraycopy(src, off + start, tail, 0, total);
                    emitLast(bos, tail);
                }
            } else {
                int[] m = ops.get(i);
                emitSeq(bos, src, off + m[1], 0, m[3], m[2]);
                i++;
            }
        }
        return bos.toByteArray();
    }

    /** 登记匹配；同时做“向后延伸”，把紧挨在前面的字面量吞进匹配（lz4hc 的关键优化）。 */
    private static void register(int[] mlen, int[] moff, int idx, int L, int off_, byte[] src, int base, int i) {
        if (L < 4) return;
        if (L > mlen[idx]) { mlen[idx] = L; moff[idx] = off_; }
        int b = 0;
        while (b < 255 && i - b - 1 >= base && i - b - 1 - off_ >= base
                && src[i - b - 1] == src[i - b - 1 - off_]) b++;
        if (b > 0) {
            int j = idx - b;
            if (j >= 0 && L + b > mlen[j]) { mlen[j] = L + b; moff[j] = off_; }
        }
    }

    /** 在一个候选（偏移, 最长匹配）上，按“代价边界长度”做转移。 */
    private static void relaxAll(int[] dp, int[] clen, int[] coff, int i, int L, int off, int n) {
        if (L < 4) return;
        // LZ4 规范：① 最后 5 个字节必须是字面量；② 最后一个匹配必须在末尾 12 字节之前开始
        if (i > n - 12) return;
        int maxL = Math.min(L, n - i - 5);
        if (maxL < 4) return;
        int limit = Math.min(maxL, 24);
        for (int l = 4; l <= limit; l++) relax(dp, clen, coff, i, l, off);
        for (int base = 19; base - 1 <= maxL; base += 255) {
            int a = base - 1, b = base;
            if (a >= 4 && a <= maxL) relax(dp, clen, coff, i, a, off);
            if (b >= 4 && b <= maxL) relax(dp, clen, coff, i, b, off);
        }
        relax(dp, clen, coff, i, maxL, off);
    }

    private static void relax(int[] dp, int[] clen, int[] coff, int i, int l, int off) {
        int cost = dp[i] + 3 + extCost(l, 4);
        if (cost < dp[i + l]) { dp[i + l] = cost; clen[i + l] = l; coff[i + l] = off; }
    }

    private static void emitSeq(java.io.ByteArrayOutputStream bos, byte[] src, int litStart, int litLen, int offset, int matchLen) {
        int token = 0;
        if (litLen >= 15) token = 0xF0; else token = litLen << 4;
        int ml = matchLen - 4;
        if (ml >= 15) token |= 0x0F; else token |= ml;
        bos.write(token);
        if (litLen >= 15) {
            int l = litLen - 15;
            while (l >= 255) { bos.write(255); l -= 255; }
            bos.write(l);
        }
        bos.write(src, litStart, litLen);
        bos.write(offset & 0xFF);
        bos.write((offset >>> 8) & 0xFF);
        if (ml >= 15) {
            int l = ml - 15;
            while (l >= 255) { bos.write(255); l -= 255; }
            bos.write(l);
        }
    }

    private static void emitLast(java.io.ByteArrayOutputStream bos, byte[] lit) {
        int len = lit.length;
        if (len >= 15) {
            bos.write(0xF0);
            int l = len - 15;
            while (l >= 255) { bos.write(255); l -= 255; }
            bos.write(l);
        } else {
            bos.write(len << 4);
        }
        bos.write(lit, 0, len);
    }
}
