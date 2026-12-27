package azptool;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * UnityCN / 蛮啾变体 ArchiveStorage：只对 LZ4 的控制字节做 nibble 置换。
 * 信封布局（从段内 header 之后开始）：
 *   u32 unknown | data[16] | key[16] | pad(1) | data_sig[16] | key_sig[16] | pad(1)
 * 用 KEY 做 AES-128-ECB 解开两组向量，得到 16 字节 index 表与 16 字节 substitute 表。
 */
public final class ArchiveCrypto {

    public static final byte[] KEY = unhex("7a346c32336268352333356826333231");
    public static final byte[] SIGNATURE = "#$manjuuunity*!@".getBytes();

    private final int[] indexTbl = new int[16];
    private final int[] sub = new int[16];
    public int endPos;

    private ArchiveCrypto() {}

    public static ArchiveCrypto parse(byte[] buf, int pos) {
        ArchiveCrypto c = new ArchiveCrypto();
        int p = pos;
        p += 4; // unknown_1
        byte[] data = Util.slice(buf, p, 16); p += 16;
        byte[] key  = Util.slice(buf, p, 16); p += 16;
        p += 1;
        byte[] dataSig = Util.slice(buf, p, 16); p += 16;
        byte[] keySig  = Util.slice(buf, p, 16); p += 16;
        p += 1;
        c.endPos = p;

        byte[] sig = decryptVector(keySig, dataSig);
        for (int i = 0; i < 16; i++) {
            if (sig[i] != SIGNATURE[i]) {
                throw new IllegalStateException("签名不匹配：这不是蛮啾的加密包，或 KEY 不对");
            }
        }
        byte[] d = decryptVector(key, data);
        int[] nib = new int[32];
        for (int i = 0; i < 16; i++) {
            nib[i * 2] = (d[i] >> 4) & 0xF;
            nib[i * 2 + 1] = d[i] & 0xF;
        }
        System.arraycopy(nib, 0, c.indexTbl, 0, 16);
        for (int j = 0; j < 4; j++) {
            for (int i = 0; i < 4; i++) {
                c.sub[j * 4 + i] = nib[16 + i * 4 + j];
            }
        }
        return c;
    }

    private static byte[] decryptVector(byte[] a, byte[] b) {
        byte[] enc = aesEcb(a);
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) out[i] = (byte) (enc[i] ^ b[i]);
        return out;
    }

    private static byte[] aesEcb(byte[] block16) {
        try {
            Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"));
            return c.doFinal(block16);
        } catch (Exception e) {
            throw new IllegalStateException("AES 初始化失败", e);
        }
    }

    private int mix(int idx) {
        return sub[((idx >> 2) & 3) + 4] + sub[idx & 3] + sub[((idx >> 4) & 3) + 8] + sub[((idx % 256) >> 6) + 12];
    }

    /** 解密一个 LZ4 块的“控制字节”。 */
    public byte[] decryptBlock(byte[] data, int blockIndex) {
        byte[] out = data.clone();
        int n = out.length, off = 0, tokIdx = blockIndex;
        while (off < n) {
            int idx = tokIdx, b;
            // 读 token
            b = mix(idx);
            int v = out[off] & 0xFF;
            out[off] = (byte) ((((indexTbl[v & 0xF] - b) & 0xF) | (0x10 * (indexTbl[v >> 4] - b))) & 0xFF);
            int token = out[off] & 0xFF;
            off++; idx++;
            int high = token >> 4, low = token & 0xF;
            if (high == 15) {
                int x = 0xFF;
                while (x == 0xFF) {
                    b = mix(idx);
                    int vv = out[off] & 0xFF;
                    out[off] = (byte) ((((indexTbl[vv & 0xF] - b) & 0xF) | (0x10 * (indexTbl[vv >> 4] - b))) & 0xFF);
                    x = out[off] & 0xFF; high += x; off++; idx++;
                }
            }
            off += high;
            if (off < n) {
                for (int k = 0; k < 2; k++) {
                    b = mix(idx);
                    int vv = out[off] & 0xFF;
                    out[off] = (byte) ((((indexTbl[vv & 0xF] - b) & 0xF) | (0x10 * (indexTbl[vv >> 4] - b))) & 0xFF);
                    off++; idx++;
                }
                if (low == 15) {
                    int x = 0xFF;
                    while (x == 0xFF) {
                        b = mix(idx);
                        int vv = out[off] & 0xFF;
                        out[off] = (byte) ((((indexTbl[vv & 0xF] - b) & 0xF) | (0x10 * (indexTbl[vv >> 4] - b))) & 0xFF);
                        x = out[off] & 0xFF; off++; idx++;
                    }
                }
            }
            tokIdx++;
        }
        return out;
    }

    /** 重新加密一个 LZ4 块（decryptBlock 的逆运算）。 */
    public byte[] encryptBlock(byte[] plain, int blockIndex) {
        int[] inv = new int[16];
        for (int i = 0; i < 16; i++) inv[indexTbl[i]] = i;
        byte[] out = plain.clone();
        int n = out.length, off = 0, tokIdx = blockIndex;
        while (off < n) {
            int idx = tokIdx, b;
            b = mix(idx);
            int v = plain[off] & 0xFF;
            out[off] = (byte) (inv[((v >> 4) + b) & 15] * 16 + inv[((v & 15) + b) & 15]);
            int token = v;
            off++; idx++;
            int high = token >> 4, low = token & 0xF;
            if (high == 15) {
                int x = 0xFF;
                while (x == 0xFF) {
                    b = mix(idx);
                    int vv = plain[off] & 0xFF;
                    out[off] = (byte) (inv[((vv >> 4) + b) & 15] * 16 + inv[((vv & 15) + b) & 15]);
                    x = vv; high += x; off++; idx++;
                }
            }
            off += high;
            if (off < n) {
                for (int k = 0; k < 2; k++) {
                    b = mix(idx);
                    int vv = plain[off] & 0xFF;
                    out[off] = (byte) (inv[((vv >> 4) + b) & 15] * 16 + inv[((vv & 15) + b) & 15]);
                    off++; idx++;
                }
                if (low == 15) {
                    int x = 0xFF;
                    while (x == 0xFF) {
                        b = mix(idx);
                        int vv = plain[off] & 0xFF;
                        out[off] = (byte) (inv[((vv >> 4) + b) & 15] * 16 + inv[((vv & 15) + b) & 15]);
                        x = vv; off++; idx++;
                    }
                }
            }
            tokIdx++;
        }
        return out;
    }

    public static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }
}
