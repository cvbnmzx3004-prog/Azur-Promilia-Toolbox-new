package azptool;

import java.util.Arrays;

/** LZ4 块格式（无帧头）：解压 + 高压缩比压缩。纯 Java，无 native 依赖。 */
public final class Lz4Block {
    private Lz4Block() {}

    public static byte[] decompress(byte[] src, int off, int len, int expectedSize) {
        byte[] dst = new byte[expectedSize];
        int sp = off, send = off + len, dp = 0;
        while (true) {
            if (sp >= send) throw new IllegalArgumentException("LZ4: 提前结束");
            int token = src[sp++] & 0xFF;
            int litLen = token >>> 4;
            if (litLen == 15) {
                int b;
                do { if (sp >= send) throw new IllegalArgumentException("LZ4: 字面量长度越界");
                     b = src[sp++] & 0xFF; litLen += b; } while (b == 255);
            }
            if (sp + litLen > send) throw new IllegalArgumentException("LZ4: 字面量越界");
            if (dp + litLen > dst.length) throw new IllegalArgumentException("LZ4: 输出越界");
            System.arraycopy(src, sp, dst, dp, litLen);
            sp += litLen; dp += litLen;
            if (sp >= send) break;
            if (sp + 2 > send) throw new IllegalArgumentException("LZ4: 缺少 offset");
            int moff = (src[sp] & 0xFF) | ((src[sp + 1] & 0xFF) << 8);
            sp += 2;
            int matchLen = token & 0x0F;
            if (matchLen == 15) {
                int b;
                do { if (sp >= send) throw new IllegalArgumentException("LZ4: 匹配长度越界");
                     b = src[sp++] & 0xFF; matchLen += b; } while (b == 255);
            }
            matchLen += 4;
            if (moff == 0 || moff > dp) throw new IllegalArgumentException("LZ4: offset 非法 " + moff);
            if (dp + matchLen > dst.length) throw new IllegalArgumentException("LZ4: 匹配输出越界");
            int mp = dp - moff;
            for (int i = 0; i < matchLen; i++) dst[dp + i] = dst[mp + i];
            dp += matchLen;
        }
        if (dp != expectedSize) throw new IllegalArgumentException("LZ4: 解压长度不符 " + dp + " != " + expectedSize);
        return dst;
    }

    /**
     * 保持原块的 token 结构不变，只把字面量换成 newPlain 里的新内容。
     * 长度与原文完全相同 —— 适合“只改几个字节”的场合，永远不会撑破槽位。
     * 返回 null 表示改动落在匹配区（解码结果会和目标不一致），调用方需回退到重压缩。
     */
    public static byte[] reencode(byte[] origLz4, byte[] newPlain, int plainLen) {
        byte[] dst = new byte[origLz4.length];
        int sp = 0, dp = 0, olen = origLz4.length;
        try {
            while (true) {
                if (sp >= olen) return null;
                int tokenPos = sp;
                int token = origLz4[sp++] & 0xFF;
                dst[tokenPos] = (byte) token;
                int litLen = token >>> 4;
                if (litLen == 15) {
                    int b;
                    do {
                        if (sp >= olen) return null;
                        b = origLz4[sp] & 0xFF;
                        dst[sp++] = (byte) b;
                        litLen += b;
                    } while (b == 255);
                }
                if (dp + litLen > plainLen || sp + litLen > olen) return null;
                System.arraycopy(newPlain, dp, dst, sp, litLen);
                sp += litLen;
                dp += litLen;
                if (sp >= olen) break;
                if (sp + 2 > olen) return null;
                dst[sp] = origLz4[sp];
                dst[sp + 1] = origLz4[sp + 1];
                sp += 2;
                int matchLen = token & 0x0F;
                if (matchLen == 15) {
                    int b;
                    do {
                        if (sp >= olen) return null;
                        b = origLz4[sp] & 0xFF;
                        dst[sp++] = (byte) b;
                        matchLen += b;
                    } while (b == 255);
                }
                dp += matchLen + 4;
                if (dp > plainLen) return null;
            }
        } catch (RuntimeException e) {
            return null;
        }
        if (dp != plainLen) return null;
        // 自证：解出来必须等于目标明文
        byte[] check = decompress(dst, 0, dst.length, plainLen);
        for (int i = 0; i < plainLen; i++) if (check[i] != newPlain[i]) return null;
        return dst;
    }

    /** 严格校验一个 LZ4 块是否符合规范（我们的解码器偏宽松，这里单独卡规则）。 */
    public static boolean checkStrict(byte[] src, int off, int len, int expectedSize) {
        int sp = off, send = off + len, dp = 0;
        int lastMatchStart = -1, lastMatchEnd = -1;
        try {
            while (true) {
                if (sp >= send) return false;
                int token = src[sp++] & 0xFF;
                int litLen = token >>> 4;
                if (litLen == 15) {
                    int b;
                    do { if (sp >= send) return false; b = src[sp++] & 0xFF; litLen += b; } while (b == 255);
                }
                if (sp + litLen > send || dp + litLen > expectedSize) return false;
                sp += litLen; dp += litLen;
                if (sp == send) break;                 // 最后一段：只允许字面量
                if (sp + 2 > send) return false;
                int moff = (src[sp] & 0xFF) | ((src[sp + 1] & 0xFF) << 8);
                sp += 2;
                int ml = token & 0x0F;
                if (ml == 15) {
                    int b;
                    do { if (sp >= send) return false; b = src[sp++] & 0xFF; ml += b; } while (b == 255);
                }
                ml += 4;
                if (moff == 0 || moff > dp) return false;
                if (dp + ml > expectedSize) return false;
                lastMatchStart = dp;
                lastMatchEnd = dp + ml;
                dp += ml;
            }
            if (dp != expectedSize) return false;
            // 规范：最后 5 字节必须是字面量；最后一个匹配必须在末尾 12 字节之前开始
            if (lastMatchEnd > expectedSize - 5) return false;
            if (lastMatchStart > expectedSize - 12) return false;
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static int hash4(byte[] s, int p) {
        int v = (s[p] & 0xFF) | ((s[p + 1] & 0xFF) << 8) | ((s[p + 2] & 0xFF) << 16) | ((s[p + 3] & 0xFF) << 24);
        return ((v * 0x9E3779B1) >>> 16) & 0xFFFF;
    }

    public static byte[] compress(byte[] src, int off, int len, int level) {
        int depth = level >= 12 ? 4096 : (level >= 9 ? 256 : 16);
        return compressDepth(src, off, len, depth, level >= 9 ? 2 : 1);
    }

    public static byte[] compressDepth(byte[] src, int off, int len, int searchDepth, int lazySteps) {
        final int maxDist = 65535;
        final boolean lazy = lazySteps > 1;

        byte[] dst = new byte[len + len / 255 + 64];
        int dp = 0, anchor = off, ip = off, end = off + len;
        if (len < 13) return emitLastLiterals(dst, 0, src, off, len);

        int mflimit = end - 12, matchlimit = end - 5;
        int[] htab = new int[1 << 16];
        Arrays.fill(htab, -1);
        int[] chain = new int[len];
        Arrays.fill(chain, -1);

        while (ip <= mflimit) {
            int h = hash4(src, ip);
            int cand = htab[h];
            chain[ip - off] = cand;
            htab[h] = ip;

            int bestLen = 0, bestOff = 0, tries = 0, c = cand;
            while (c >= off && tries < searchDepth && (ip - c) <= maxDist) {
                if (src[c] == src[ip] && src[c + 1] == src[ip + 1] && src[c + 2] == src[ip + 2] && src[c + 3] == src[ip + 3]) {
                    int l = 4;
                    while (ip + l < matchlimit && src[c + l] == src[ip + l]) l++;
                    if (l > bestLen) { bestLen = l; bestOff = ip - c; if (l >= 160) break; }
                }
                c = chain[c - off];
                tries++;
            }

            if (bestLen >= 4 && ip + bestLen > matchlimit) bestLen = matchlimit - ip;
            if (bestLen >= 4) {
                if (lazy && ip + 1 <= mflimit) {
                    int c2 = htab[hash4(src, ip + 1)];
                    int l2 = 0, t2 = 0;
                    while (c2 >= off && t2 < searchDepth / 2 && (ip + 1 - c2) <= maxDist) {
                        if (src[c2] == src[ip + 1]) {
                            int l = 4;
                            while (ip + 1 + l < matchlimit && src[c2 + l] == src[ip + 1 + l]) l++;
                            if (l > l2) l2 = l;
                        }
                        c2 = chain[c2 - off];
                        t2++;
                    }
                    if (l2 > bestLen + 1) { ip++; continue; }
                }
                dp = emitSequence(dst, dp, src, anchor, ip - anchor, bestOff, bestLen);
                int matchEnd = ip + bestLen;
                for (int k = ip + 1; k < matchEnd && k <= mflimit; k++) {
                    int hh = hash4(src, k);
                    chain[k - off] = htab[hh];
                    htab[hh] = k;
                }
                ip = matchEnd;
                anchor = ip;
            } else {
                ip++;
            }
        }
        return emitLastLiterals(dst, dp, src, anchor, end - anchor);
    }

    private static int emitSequence(byte[] dst, int dp, byte[] src, int litStart, int litLen, int offset, int matchLen) {
        int tokenPos = dp++;
        if (litLen >= 15) {
            dst[tokenPos] = (byte) 0xF0;
            int l = litLen - 15;
            while (l >= 255) { dst[dp++] = (byte) 255; l -= 255; }
            dst[dp++] = (byte) l;
        } else {
            dst[tokenPos] = (byte) (litLen << 4);
        }
        System.arraycopy(src, litStart, dst, dp, litLen);
        dp += litLen;
        dst[dp++] = (byte) (offset & 0xFF);
        dst[dp++] = (byte) ((offset >>> 8) & 0xFF);
        int ml = matchLen - 4;
        if (ml >= 15) {
            dst[tokenPos] |= 0x0F;
            int l = ml - 15;
            while (l >= 255) { dst[dp++] = (byte) 255; l -= 255; }
            dst[dp++] = (byte) l;
        } else {
            dst[tokenPos] |= (byte) ml;
        }
        return dp;
    }

    private static byte[] emitLastLiterals(byte[] dst, int dp, byte[] src, int litStart, int litLen) {
        int tokenPos = dp++;
        if (litLen >= 15) {
            dst[tokenPos] = (byte) 0xF0;
            int l = litLen - 15;
            while (l >= 255) { dst[dp++] = (byte) 255; l -= 255; }
            dst[dp++] = (byte) l;
        } else {
            dst[tokenPos] = (byte) (litLen << 4);
        }
        System.arraycopy(src, litStart, dst, dp, litLen);
        dp += litLen;
        return Arrays.copyOf(dst, dp);
    }
}
