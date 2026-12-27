package com.azp.defog.mapnav;

/**
 * 一张底图「给大地图对齐用」的预计算：缩到 512×512（野外 4096 缩 8 倍，村庄 2048 缩 4 倍）→ 高通 → FFT。
 * 只有约 2 MB，三张图可以一直留在内存里，不用为了「在别的地图上找」再把 64 MB 的浮点底图读一遍。
 */
public final class BigMapSpectrum {

    static final int N = 512;
    /** 高通半径（512 格）：和屏幕模板那边用同一个数 */
    static final int HP = 3;

    public final String id;
    /** 底图边长（像素）与缩小倍数 */
    public final int side, cf;
    /** FFT(h + i·h²)，h = 高通后的底图 */
    final float[] re, im;

    private BigMapSpectrum(String id, int side, float[] coarse) {
        this.id = id; this.side = side; this.cf = side / N;
        float[] ones = new float[N * N];
        java.util.Arrays.fill(ones, 1f);
        re = highPass(coarse, ones, N, N, HP);
        im = new float[N * N];
        for (int i = 0; i < re.length; i++) im[i] = re[i] * re[i];
        new Fft2(N).transform(re, im, false);
    }

    private static void need(int side) {
        if (side < N || side % N != 0) throw new IllegalArgumentException("底图边长要是 " + N + " 的整数倍：" + side);
    }

    /** 直接从 8 位平面文件的内容来（不用先展开成浮点） */
    public static BigMapSpectrum of(String id, byte[] plane8, int side) {
        need(side);
        int cf = side / N;
        float[] c = new float[N * N];
        for (int y = 0; y < N * cf; y++) {
            int row = y * side, o = (y / cf) * N;
            for (int x = 0; x < N * cf; x++) c[o + x / cf] += plane8[row + x] & 255;
        }
        float k = 1f / (cf * cf);
        for (int i = 0; i < c.length; i++) c[i] *= k;
        return new BigMapSpectrum(id, side, c);
    }

    public static BigMapSpectrum of(BaseMap m) {
        need(m.plane.w);
        return new BigMapSpectrum(m.id, m.plane.w, m.plane.shrink(m.plane.w / N).v);
    }

    /** 带掩码的高通：v − 半径 r 方框内有效格的平均；无效格输出 0 */
    static float[] highPass(float[] v, float[] ok, int w, int h, int r) {
        int iw = w + 1;
        double[] sv = new double[iw * (h + 1)];
        int[] sk = new int[iw * (h + 1)];
        for (int y = 0; y < h; y++) {
            double a = 0; int b = 0;
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (ok[i] > 0) { a += v[i]; b++; }
                sv[(y + 1) * iw + x + 1] = sv[y * iw + x + 1] + a;
                sk[(y + 1) * iw + x + 1] = sk[y * iw + x + 1] + b;
            }
        }
        float[] out = new float[w * h];
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - r) * iw, y1 = Math.min(h, y + r + 1) * iw;
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (ok[i] <= 0) continue;
                int x0 = Math.max(0, x - r), x1 = Math.min(w, x + r + 1);
                int k = sk[y1 + x1] - sk[y0 + x1] - sk[y1 + x0] + sk[y0 + x0];
                out[i] = (float) (v[i] - (sv[y1 + x1] - sv[y0 + x1] - sv[y1 + x0] + sv[y0 + x0]) / k);
            }
        }
        return out;
    }
}
