package azptool;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 一个 UnityFS 段（.r 由几百段首尾相连）。
 * 布局：header(0..he) | 加密信封(he..ep) | 补齐到 16 | blocksInfo(cs) | 补齐到 16 | 块数据
 */
public final class Segment {

    public static final class Block {
        public int u, c, f;
        public byte[] raw;    // 原始存储字节（未解密）
        public byte[] lz4;    // 解密后（控制字节已还原）的 LZ4 数据
        public byte[] plain;  // 解压后的明文
    }

    public int segOffset, segSize;
    public int hp, he, ep, start, blocksStart;
    public long declaredSize;
    public int cs, us, flags;
    public ArchiveCrypto crypto;
    public byte[] info;
    public int blockCount;
    public List<Block> blocks = new ArrayList<>();
    public byte[] tail;
    public byte[] plain;
    public byte[] raw;

    // ---------------- 解析 ----------------

    public static List<int[]> walk(byte[] data) {
        List<int[]> out = new ArrayList<>();
        int p = 0, n = data.length;
        while (p + 32 <= n) {
            if (!(data[p] == 'U' && data[p + 1] == 'n' && data[p + 2] == 'i' && data[p + 3] == 't'
                    && data[p + 4] == 'y' && data[p + 5] == 'F' && data[p + 6] == 'S')) break;
            int q = p + 12;
            for (int i = 0; i < 2; i++) { while (q < n && data[q] != 0) q++; q++; }
            if (q + 8 > n) break;
            long size = Util.be64(data, q);
            if (size <= 0 || p + size > n) break;
            out.add(new int[]{p, (int) size});
            p += (int) size;
        }
        return out;
    }

    public static Segment parse(byte[] file, int off, int size) {
        Segment s = new Segment();
        s.segOffset = off;
        s.segSize = size;
        s.raw = Util.slice(file, off, size);
        byte[] buf = s.raw;

        int p = 0;
        Object[] r = Util.cstring(buf, p); p = (Integer) r[1];
        p += 4;
        r = Util.cstring(buf, p); p = (Integer) r[1];
        r = Util.cstring(buf, p); p = (Integer) r[1];
        s.hp = p;
        s.declaredSize = Util.be64(buf, p); p += 8;
        s.cs = Util.be32(buf, p); p += 4;
        s.us = Util.be32(buf, p); p += 4;
        s.flags = Util.be32(buf, p); p += 4;
        s.he = p;
        if ((s.flags & 0x400) != 0) { s.crypto = ArchiveCrypto.parse(buf, p); p = s.crypto.endPos; }
        s.ep = p;
        s.start = Util.align16(p);

        s.info = Lz4Block.decompress(buf, s.start, s.cs, s.us);
        s.blockCount = Util.be32(s.info, 16);
        int dp = s.start + s.cs;
        if ((s.flags & 0x200) != 0) dp = Util.align16(dp);
        s.blocksStart = dp;

        int total = 0;
        for (int i = 0; i < s.blockCount; i++) {
            Block b = new Block();
            b.u = Util.be32(s.info, 20 + 10 * i);
            b.c = Util.be32(s.info, 24 + 10 * i);
            b.f = Util.be16(s.info, 28 + 10 * i);
            b.raw = Util.slice(buf, dp, b.c);
            dp += b.c;
            byte[] d = b.raw;
            if ((b.f & 0x100) != 0 && s.crypto != null) d = s.crypto.decryptBlock(d, i);
            b.lz4 = d;
            int comp = b.f & 0x3F;
            if (comp == 3) b.plain = Lz4Block.decompress(d, 0, d.length, b.u);
            else if (comp == 0) b.plain = Arrays.copyOf(d, b.u);
            else throw new IllegalStateException("不支持的块压缩类型 " + comp);
            s.blocks.add(b);
            total += b.plain.length;
        }
        s.plain = new byte[total];
        int q = 0;
        for (Block b : s.blocks) { System.arraycopy(b.plain, 0, s.plain, q, b.plain.length); q += b.plain.length; }
        int tailStart = 20 + 10 * s.blockCount;
        s.tail = Arrays.copyOfRange(s.info, tailStart, s.info.length);
        return s;
    }

    // ---------------- 重建 ----------------

    /** 路径 A：保持 LZ4 结构、只替换字面量。长度与原文完全一致，永不超槽。 */
    private byte[] rebuildSameLayout(byte[] newPlain, int targetCrc) {
        int n = blocks.size();
        int[] bounds = new int[n + 1];
        for (int i = 0; i < n; i++) bounds[i + 1] = bounds[i] + blocks.get(i).u;
        byte[][] stored = new byte[n][];
        boolean any = false;
        for (int i = 0; i < n; i++) {
            Block b = blocks.get(i);
            byte[] chunk = Arrays.copyOfRange(newPlain, bounds[i], bounds[i + 1]);
            if (Arrays.equals(chunk, b.plain)) { stored[i] = b.raw; continue; }
            byte[] re = Lz4Block.reencode(b.lz4, chunk, chunk.length);
            if (re == null) return null;
            if (crypto != null && (b.f & 0x100) != 0) re = crypto.encryptBlock(re, i);
            if (re.length != b.c) return null;
            stored[i] = re;
            any = true;
        }
        if (!any) return null;
        byte[] out = raw.clone();
        int dp = blocksStart;
        for (int i = 0; i < n; i++) { System.arraycopy(stored[i], 0, out, dp, stored[i].length); dp += blocks.get(i).c; }
        if (!CrcFix.patch(out, targetCrc, ep)) return null;
        return out;
    }

    /** 对外接口：先零膨胀，再按压缩强度逐级加码。null = 该段无法无损适配。 */
    public byte[] rebuild(byte[] newPlain, int unused, int targetCrc) {
        return rebuild(newPlain, unused, targetCrc, false);
    }

    public byte[] rebuild(byte[] newPlain, int unused, int targetCrc, boolean forceAll) {
        if (newPlain.length != plain.length) throw new IllegalArgumentException("明文长度不一致");
        if (!forceAll) {
            byte[] fast = rebuildSameLayout(newPlain, targetCrc);
            if (fast != null) return fast;
        }
        for (int depth : new int[]{512, 2048, 8192, 32768, 65536}) {
            byte[] r = rebuildWithDepth(newPlain, depth, targetCrc, forceAll);
            if (r != null) return r;
        }
        return null;
    }

    /** 所有块是否符合 LZ4 规范（用来识别旧版本工具写坏的文件） */
    public boolean blocksValid() {
        for (Block b : blocks) {
            if ((b.f & 0x3F) != 3) continue;
            if (!Lz4Block.checkStrict(b.lz4, 0, b.lz4.length, b.u)) return false;
        }
        return true;
    }

    /** 路径 B：整段按指定强度重压 + 重加密 + 补齐 + CRC 配平。 */
    private byte[] rebuildWithDepth(byte[] newPlain, int depth, int targetCrc, boolean forceAll) {
        int n = blocks.size();
        int[] bounds = new int[n + 1];
        for (int i = 0; i < n; i++) bounds[i + 1] = bounds[i] + blocks.get(i).u;

        List<byte[]> comp = new ArrayList<>();
        List<int[]> ents = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Block b = blocks.get(i);
            byte[] chunk = Arrays.copyOfRange(newPlain, bounds[i], bounds[i + 1]);
            if (!forceAll && Arrays.equals(chunk, b.plain)) { comp.add(b.raw); ents.add(new int[]{chunk.length, b.raw.length, b.f}); continue; }
            byte[] c = Lz4Opt.compress(chunk, 0, chunk.length, depth);
            if (c.length >= chunk.length) { comp.add(chunk); ents.add(new int[]{chunk.length, chunk.length, 0}); continue; }
            byte[] enc = crypto != null ? crypto.encryptBlock(c, i) : c;
            comp.add(enc);
            ents.add(new int[]{chunk.length, enc.length, crypto != null ? 0x103 : 3});
        }

        byte[] ni = new byte[20 + 10 * n + tail.length];
        System.arraycopy(info, 0, ni, 0, 16);
        Util.putBe32(ni, 16, n);
        for (int i = 0; i < n; i++) {
            Util.putBe32(ni, 20 + 10 * i, ents.get(i)[0]);
            Util.putBe32(ni, 24 + 10 * i, ents.get(i)[1]);
            ni[28 + 10 * i] = (byte) ((ents.get(i)[2] >>> 8) & 0xFF);
            ni[29 + 10 * i] = (byte) (ents.get(i)[2] & 0xFF);
        }
        System.arraycopy(tail, 0, ni, 20 + 10 * n, tail.length);
        byte[] ci = Lz4Opt.compress(ni, 0, ni.length, depth);

        byte[] head = Arrays.copyOf(raw, he);
        Util.putBe64(head, hp, segSize);
        Util.putBe32(head, hp + 8, ci.length);
        Util.putBe32(head, hp + 12, ni.length);
        Util.putBe32(head, hp + 16, flags);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(head, 0, head.length);
        bos.write(raw, he, ep - he);
        int pad1 = (-bos.size()) & 15; bos.write(new byte[pad1], 0, pad1);
        bos.write(ci, 0, ci.length);
        int pad2 = (-bos.size()) & 15; bos.write(new byte[pad2], 0, pad2);
        for (byte[] c : comp) bos.write(c, 0, c.length);
        byte[] out = bos.toByteArray();
        if (out.length > segSize) return null;
        byte[] padded = Arrays.copyOf(out, segSize);
        if (!CrcFix.patch(padded, targetCrc, ep)) return null;
        return padded;
    }
}
