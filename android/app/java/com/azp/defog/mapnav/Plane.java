package com.azp.defog.mapnav;

/**
 * 单通道（亮度）图：定位只看亮度，白天 / 夜晚的色调变化不会影响匹配。
 *
 * 纯 Java，不依赖 android.*，电脑上直接跑自检（tools/selftest）。
 */
public final class Plane {

    public final int w, h;
    public final float[] v;      // 0~255，按行排列

    public Plane(int w, int h) {
        this(w, h, new float[w * h]);
    }

    public Plane(int w, int h, float[] v) {
        if (v.length != w * h) throw new IllegalArgumentException("size mismatch");
        this.w = w; this.h = h; this.v = v;
    }

    public float get(int x, int y) {
        return v[y * w + x];
    }

    /** ARGB → 亮度（Rec.601 权重，和常见灰度化一致） */
    public static Plane fromArgb(int[] px, int w, int h) {
        float[] out = new float[w * h];
        for (int i = 0; i < out.length; i++) {
            int c = px[i];
            out[i] = 0.299f * ((c >> 16) & 0xFF) + 0.587f * ((c >> 8) & 0xFF) + 0.114f * (c & 0xFF);
        }
        return new Plane(w, h, out);
    }

    /** 整数倍盒式缩小（每 f×f 取平均）；多出来的边丢掉。f=1 返回自己。 */
    public Plane shrink(int f) {
        if (f <= 1) return this;
        int nw = w / f, nh = h / f;
        float[] out = new float[nw * nh];
        float inv = 1f / (f * f);
        for (int y = 0; y < nh; y++) {
            for (int x = 0; x < nw; x++) {
                float s = 0;
                for (int j = 0; j < f; j++) {
                    int row = (y * f + j) * w + x * f;
                    for (int i = 0; i < f; i++) s += v[row + i];
                }
                out[y * nw + x] = s * inv;
            }
        }
        return new Plane(nw, nh, out);
    }

    /**
     * 高通：减去半径 r 的方框平均（边上按实际覆盖的面积平均）。去掉缓慢的明暗渐变，只留边缘、道路、岸线这类「结构」。
     * 为什么需要：在亮度上直接做 ZNCC，两片都只有一个平缓渐变的地形（大片森林、水面）会得到很高的相关系数，
     * 实测合成数据里「别的地图」的画面能拿到 0.93；高通之后渐变被去掉，这类画面的纹理强度掉到阈值以下，直接不定位。
     */
    public Plane highPass(int r) {
        if (r < 1) return this;
        final float[] out = new float[w * h];
        final int rows = Math.min(h, 2 * r + 1);
        final float[][] ring = new float[rows][];
        final double[] col = new double[w];
        for (int k = 0; k <= r && k < h; k++) addHorizRow(k, ring, col, rows, r);
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - r), y1 = Math.min(h - 1, y + r);
            int yc = y1 - y0 + 1;
            for (int x = 0; x < w; x++) {
                int xc = Math.min(w - 1, x + r) - Math.max(0, x - r) + 1;
                out[y * w + x] = (float) (v[y * w + x] - col[x] / ((double) xc * yc));
            }
            if (y + 1 < h) {
                int remove = y - r, add = y + r + 1;
                if (remove >= 0) {
                    float[] hs = ring[remove % rows];
                    if (hs != null) for (int x = 0; x < w; x++) col[x] -= hs[x];
                    ring[remove % rows] = null;
                }
                if (add < h) addHorizRow(add, ring, col, rows, r);
            }
        }
        return new Plane(w, h, out);
    }

    /** 一行的水平窗口和（float，最多 255×(2r+1)），累进纵向的 col[]。滑动窗口，O(w) 时间、O((2r+1)×w) 内存 */
    private void addHorizRow(int y, float[][] ring, double[] col, int rows, int r) {
        float[] hs = new float[w];
        int lo = 0, hi = -1;
        double run = 0;
        for (int x = 0; x < w; x++) {
            int nh = Math.min(w - 1, x + r);
            int nl = Math.max(0, x - r);
            while (hi < nh) { hi++; run += v[y * w + hi]; }
            while (lo < nl) { run -= v[y * w + lo]; lo++; }
            hs[x] = (float) run;
            col[x] += hs[x];
        }
        ring[y % rows] = hs;
    }

    /** 积分图，大小 (w+1)×(h+1)：任意矩形的像素和 O(1) */
    public double[] integral() {
        int iw = w + 1;
        double[] s = new double[iw * (h + 1)];
        for (int y = 0; y < h; y++) {
            double run = 0;
            for (int x = 0; x < w; x++) {
                run += v[y * w + x];
                s[(y + 1) * iw + (x + 1)] = s[y * iw + (x + 1)] + run;
            }
        }
        return s;
    }
}
