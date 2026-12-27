package com.azp.defog.mapnav;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 定位用的底图：把 8 位亮度底图重采样成「1 像素 = 1u」（和小地图同一个尺度）、做过高通的 8 位图，外加一张缩小 COARSE 倍的粗图。
 *
 * 好处：底图和小地图同尺度，模板不用再缩放；野外地图从 4096² 的 float（原图 + 高通图共 128 MB）降到约 9 MB；
 * 算一次写进缓存文件，之后读文件即可。逐行流式计算，过程中也不会占用大块内存。纯 Java。
 */
public final class UMap {

    /** 高通后的放大倍数：地形的高通值大多在 ±30 以内，放大 2 倍减少取整误差 */
    static final int GAIN = 2;
    public static final int COARSE = 4;
    private static final int MAGIC = 0x415A5534;      // AZU4：算法变了就改，旧缓存自动作废

    public final Mat8 fine, coarse;
    /** 1u 等于多少底图像素；底图边长 */
    public final double pxPerU;
    public final int baseSide;
    /** 可到达区域（粗图尺度，1 = 可能站人）；null = 不限制 */
    private volatile byte[] reach;

    private UMap(Mat8 fine, Mat8 coarse, double pxPerU, int baseSide) {
        this.fine = fine; this.coarse = coarse; this.pxPerU = pxPerU; this.baseSide = baseSide;
    }

    /** @param p8 底图亮度 0~255，side×side */
    public static UMap build(byte[] p8, int side, double pxPerU) {
        final int n = (int) Math.floor(side / pxPerU);
        // 1) 面积平均重采样到 1u / 像素
        final byte[] a = new byte[n * n];
        final int[] x0 = new int[n], x1 = new int[n];
        for (int i = 0; i < n; i++) {
            // 第 i 格中心对应底图像素 i*pxPerU（整数 = 像素中心，和旧定位器的约定一致）
            x0[i] = Math.max(0, (int) Math.round((i - 0.5) * pxPerU + 0.01));
            x1[i] = Math.min(side - 1, Math.max(x0[i], (int) Math.round((i + 0.5) * pxPerU - 0.01)));
        }
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            int s = 0, c = 0;
            for (int y = x0[j]; y <= x1[j]; y++) for (int x = x0[i]; x <= x1[i]; x++) { s += p8[y * side + x] & 255; c++; }
            a[j * n + i] = (byte) ((s + c / 2) / c);
        }
        // 2) 高通：列方向滚动和
        final int r = MiniView.HP;
        final byte[] out = new byte[n * n];
        final int[] col = new int[n];
        for (int y = 0; y <= Math.min(r, n - 1); y++) for (int x = 0; x < n; x++) col[x] += a[y * n + x] & 255;
        for (int y = 0; y < n; y++) {
            int yc = Math.min(n - 1, y + r) - Math.max(0, y - r) + 1;
            long run = 0;
            for (int x = 0; x < Math.min(r, n); x++) run += col[x];
            for (int x = 0; x < n; x++) {
                if (x + r < n) run += col[x + r];
                if (x - r - 1 >= 0) run -= col[x - r - 1];
                int xc = Math.min(n - 1, x + r) - Math.max(0, x - r) + 1;
                int q = Math.round(((a[y * n + x] & 255) - run / (float) (xc * yc)) * GAIN);
                out[y * n + x] = (byte) (q > 127 ? 127 : q < -127 ? -127 : q);
            }
            if (y + r + 1 < n) for (int x = 0; x < n; x++) col[x] += a[(y + r + 1) * n + x] & 255;
            if (y - r >= 0) for (int x = 0; x < n; x++) col[x] -= a[(y - r) * n + x] & 255;
        }
        Mat8 fine = new Mat8(n, n, out);
        return new UMap(fine, shrink(fine, COARSE), pxPerU, side);
    }

    /** 粗图第 i 格覆盖 [i*f - f/2, i*f - f/2 + f)，和 Mat8.tpl 的缩小方式对齐 */
    static Mat8 shrink(Mat8 m, int f) {
        int n = m.w / f, h = m.h / f;
        byte[] o = new byte[n * h];
        for (int j = 0; j < h; j++) for (int i = 0; i < n; i++) {
            int s = 0, c = 0;
            for (int b = 0; b < f; b++) for (int a = 0; a < f; a++) {
                int x = i * f - f / 2 + a, y = j * f - f / 2 + b;
                if (x < 0 || y < 0) continue;
                s += m.v[y * m.w + x]; c++;
            }
            o[j * n + i] = (byte) Math.round(s / (float) c);
        }
        return new Mat8(n, h, o);
    }

    /** 底图像素 ↔ u */
    public double toU(double basePx) { return basePx / pxPerU; }

    public double toBase(double u) { return u * pxPerU; }

    /**
     * 用点位（底图像素坐标）圈出「人能走到的地方」：每个点周围 radiusU 以内。
     * 全图搜索只在里面找：地图四周的云海和远景占一半面积，又最容易认错。点太少（村庄、没有点位文件）就不限制。
     */
    public void setReach(double[] bx, double[] by, int n, double radiusU) {
        if (n < 400) { reach = null; return; }
        final int w = coarse.w, h = coarse.h, r = (int) Math.ceil(radiusU / COARSE);
        byte[] m = new byte[w * h];
        for (int i = 0; i < n; i++) {
            int cx = (int) Math.round(toU(bx[i]) / COARSE), cy = (int) Math.round(toU(by[i]) / COARSE);
            for (int y = Math.max(0, cy - r); y <= Math.min(h - 1, cy + r); y++)
                for (int x = Math.max(0, cx - r); x <= Math.min(w - 1, cx + r); x++)
                    if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) m[y * w + x] = 1;
        }
        reach = m;
    }

    byte[] reach() { return reach; }

    public void save(OutputStream os) throws IOException {
        DataOutputStream o = new DataOutputStream(os);
        o.writeInt(MAGIC); o.writeInt(fine.w); o.writeInt(baseSide); o.writeDouble(pxPerU);
        o.write(fine.v);
        o.flush();
    }

    /** 缓存对不上（版本 / 比例 / 尺寸变了、文件不完整）返回 null */
    public static UMap load(InputStream is, int side, double pxPerU) throws IOException {
        DataInputStream in = new DataInputStream(is);
        if (in.readInt() != MAGIC) return null;
        int n = in.readInt();
        if (in.readInt() != side || Math.abs(in.readDouble() - pxPerU) > 1e-9 || n != (int) Math.floor(side / pxPerU)) return null;
        byte[] b = new byte[n * n];
        in.readFully(b);
        Mat8 f = new Mat8(n, n, b);
        return new UMap(f, shrink(f, COARSE), pxPerU, side);
    }
}
