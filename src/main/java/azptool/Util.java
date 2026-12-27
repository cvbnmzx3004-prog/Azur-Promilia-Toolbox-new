package azptool;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** 小工具：大端读取、对齐、十六进制。全部按“无符号”语义返回 int/long。 */
public final class Util {
    private Util() {}

    public static int be16(byte[] b, int p) { return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF); }

    public static int be32(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    public static long be64(byte[] b, int p) {
        return ((long) be32(b, p) << 32) | (be32(b, p + 4) & 0xFFFFFFFFL);
    }

    public static int le32(byte[] b, int p) {
        return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8) | ((b[p + 2] & 0xFF) << 16) | ((b[p + 3] & 0xFF) << 24);
    }

    public static long le64(byte[] b, int p) {
        return (le32(b, p) & 0xFFFFFFFFL) | ((long) le32(b, p + 4) << 32);
    }

    public static void putLe32(byte[] b, int p, int v) {
        b[p] = (byte) v; b[p + 1] = (byte) (v >>> 8); b[p + 2] = (byte) (v >>> 16); b[p + 3] = (byte) (v >>> 24);
    }

    public static void putBe32(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24); b[p + 1] = (byte) (v >>> 16); b[p + 2] = (byte) (v >>> 8); b[p + 3] = (byte) v;
    }

    public static void putBe64(byte[] b, int p, long v) {
        for (int i = 0; i < 8; i++) b[p + i] = (byte) (v >>> (56 - 8 * i));
    }

    public static int align16(int v) { return (v + 15) & ~15; }

    /** 读以 \0 结尾的 ASCII 字符串，返回 {字符串, 结束位置}。 */
    public static Object[] cstring(byte[] b, int p) {
        int e = p;
        while (e < b.length && b[e] != 0) e++;
        String s = new String(b, p, e - p, StandardCharsets.ISO_8859_1);
        return new Object[]{s, e + 1};
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }

    public static byte[] slice(byte[] b, int from, int len) { return Arrays.copyOfRange(b, from, from + len); }

    public static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        for (byte[] p : parts) bos.write(p, 0, p.length);
        return bos.toByteArray();
    }
}
