package com.azp.defog.mapnav;

/**
 * 8 位图上的带掩码 ZNCC（整数版）。和 Zncc 算的是同一个量，差别只在速度和内存：
 * 点按行分成连续的段，内层循环没有间接寻址、没有浮点；底图从 float 换成 byte，内存是原来的 1/4。
 * 纯 Java。
 */
public final class Mat8 {

    public final int w, h;
    public final byte[] v;

    public Mat8(int w, int h, byte[] v) { this.w = w; this.h = h; this.v = v; }

    /** 一组参与匹配的点（按行连续段）+ 模板值 */
    public static final class Tpl {
        final int runs, n, r;
        final int[] ry, rx, rl, ro;    // 段：行偏移、列偏移、长度、在 t 里的起点
        final byte[] t;
        final long st, stt;
        final double norm;

        Tpl(int runs, int n, int r, int[] ry, int[] rx, int[] rl, int[] ro, byte[] t) {
            this.runs = runs; this.n = n; this.r = r; this.ry = ry; this.rx = rx; this.rl = rl; this.ro = ro; this.t = t;
            long a = 0, b = 0;
            for (int i = 0; i < n; i++) { a += t[i]; b += t[i] * t[i]; }
            st = a; stt = b;
            norm = n == 0 ? 0 : Math.sqrt(Math.max(0, b - a * (double) a / n));
        }

        public int size() { return n; }
    }

    /**
     * 从 side×side 的值 / 掩码切模板。step > 1 时按 step 盒式缩小（一格里至少一半有效才算）。
     * maxR 是缩小前的半径上限；rowSkip = 2 表示隔行取（粗搜用，点数减半）。
     */
    public static Tpl tpl(byte[] v, boolean[] mask, int side, int step, int maxR, int rowSkip) {
        final int c = side / 2, r = maxR / step;
        final int cap = (2 * r + 1);
        int[] ry = new int[cap * cap], rx = new int[cap * cap], rl = new int[cap * cap], ro = new int[cap * cap];
        byte[] t = new byte[cap * cap];
        int runs = 0, n = 0;
        final int half = step / 2;
        for (int j = -r; j <= r; j += rowSkip) {
            boolean open = false;
            for (int i = -r; i <= r; i++) {
                boolean good = i * i + j * j <= r * r;
                int val = 0;
                if (good) {
                    int s = 0, k = 0;
                    for (int b = 0; b < step; b++) for (int a = 0; a < step; a++) {
                        int x = c + i * step - half + a, y = c + j * step - half + b;
                        if (x < 0 || y < 0 || x >= side || y >= side) continue;
                        int o = y * side + x;
                        if (mask[o]) { s += v[o]; k++; }
                    }
                    good = k * 2 >= step * step;
                    if (good) val = Math.round(s / (float) k);
                }
                if (good) {
                    if (!open) { ry[runs] = j; rx[runs] = i; rl[runs] = 0; ro[runs] = n; runs++; open = true; }
                    t[n++] = (byte) val;
                    rl[runs - 1]++;
                } else open = false;
            }
        }
        return new Tpl(runs, n, r, java.util.Arrays.copyOf(ry, runs), java.util.Arrays.copyOf(rx, runs),
                java.util.Arrays.copyOf(rl, runs), java.util.Arrays.copyOf(ro, runs), java.util.Arrays.copyOf(t, n));
    }

    public boolean inside(Tpl t, int cx, int cy) {
        return cx >= t.r && cy >= t.r && cx < w - t.r && cy < h - t.r;
    }

    /** 圆心在 (cx, cy) 的相关系数；越界或底图这里是纯色返回 -1 */
    public float score(Tpl t, int cx, int cy) {
        if (!inside(t, cx, cy) || t.norm < 1) return -1f;
        final byte[] b = v, tv = t.t;
        int sb = 0, sbb = 0, sbt = 0;
        final int base = cy * w + cx;
        for (int q = 0; q < t.runs; q++) {
            int p = base + t.ry[q] * w + t.rx[q], o = t.ro[q];
            final int len = t.rl[q];
            for (int k = 0; k < len; k++) {
                int x = b[p + k];
                sb += x; sbb += x * x; sbt += x * tv[o + k];
            }
        }
        double var = sbb - sb * (double) sb / t.n;
        if (var < 2.0 * t.n) return -1f;
        return (float) ((sbt - sb * (double) t.st / t.n) / (t.norm * Math.sqrt(var)));
    }

    /**
     * 截尾得分：先按标准化残差丢掉最不像的 (1-keep)，再对剩下的点求相关系数。
     * 彩色图标、视野扇形会落在被丢掉的部分里。随机位置也会因此变高，阈值要单独定。
     */
    public float trimmed(Tpl t, int cx, int cy, double keep) {
        if (!inside(t, cx, cy) || t.norm < 1) return -1f;
        final int base = cy * w + cx, n = t.n;
        final byte[] bs = new byte[n];
        int sb = 0, sbb = 0;
        for (int q = 0; q < t.runs; q++) {
            int p = base + t.ry[q] * w + t.rx[q], o = t.ro[q];
            for (int k = 0; k < t.rl[q]; k++) { int x = v[p + k]; bs[o + k] = (byte) x; sb += x; sbb += x * x; }
        }
        double mb = sb / (double) n, vb = sbb / (double) n - mb * mb;
        double mt = t.st / (double) n, vt = t.stt / (double) n - mt * mt;
        if (vb < 2 || vt < 0.5) return -1f;
        final float ib = (float) (1 / Math.sqrt(vb)), it = (float) (1 / Math.sqrt(vt));
        // 残差直方图选阈值，不排序
        final int[] hist = new int[256];
        final byte[] bin = new byte[n];
        for (int i = 0; i < n; i++) {
            float d = Math.abs((float) (bs[i] - mb) * ib - (float) (t.t[i] - mt) * it);
            int k = Math.min(255, (int) (d * 48));
            bin[i] = (byte) k; hist[k]++;
        }
        int lim = 0, acc = 0, want = (int) (keep * n);
        while (lim < 255 && acc + hist[lim] <= want) acc += hist[lim++];
        long a = 0, aa = 0, b = 0, bb = 0, ab = 0; int m = 0;
        for (int i = 0; i < n; i++) {
            if ((bin[i] & 255) > lim) continue;
            int x = bs[i], y = t.t[i];
            a += x; aa += x * x; b += y; bb += y * y; ab += x * y; m++;
        }
        if (m < 50) return -1f;
        double va = aa - a * (double) a / m, vy = bb - b * (double) b / m;
        if (va < m || vy < m * 0.5) return -1f;
        return (float) ((ab - a * (double) b / m) / Math.sqrt(va * vy));
    }

    public static final class Hit {
        public int x, y;
        public double sx, sy;
        public float score = -1, second = -1;
    }

    /** 小窗口穷举 + 亚像素；prior > 0 时离 (px, py) 越远越扣分（岸线 / 直路上不乱滑）。second = 离峰 excl 以外的最高分 */
    public Hit search(Tpl t, int x0, int y0, int x1, int y1, double px, double py, double prior, int excl) {
        final int ww = x1 - x0 + 1, hh = y1 - y0 + 1;
        float[] s = new float[ww * hh];
        int bi = -1; double best = -9;
        final double rad = Math.max(1, Math.max(ww, hh) / 2.0);
        for (int y = 0; y < hh; y++) for (int x = 0; x < ww; x++) {
            float q = score(t, x0 + x, y0 + y);
            s[y * ww + x] = q;
            if (q <= -1f) continue;
            double dx = (x0 + x - px) / rad, dy = (y0 + y - py) / rad, adj = q - prior * (dx * dx + dy * dy);
            if (adj > best) { best = adj; bi = y * ww + x; }
        }
        if (bi < 0) return null;
        Hit h = new Hit();
        int ix = bi % ww, iy = bi / ww;
        h.x = x0 + ix; h.y = y0 + iy; h.score = s[bi]; h.sx = h.x; h.sy = h.y;
        if (ix > 0 && ix < ww - 1) h.sx += peak(s[bi - 1], s[bi], s[bi + 1]);
        if (iy > 0 && iy < hh - 1) h.sy += peak(s[bi - ww], s[bi], s[bi + ww]);
        for (int y = 0; y < hh; y++) for (int x = 0; x < ww; x++)
            if ((Math.abs(x - ix) > excl || Math.abs(y - iy) > excl) && s[y * ww + x] > h.second) h.second = s[y * ww + x];
        return h;
    }

    private static double peak(float l, float c, float r) {
        if (l <= -1f || r <= -1f) return 0;
        double den = l - 2 * c + r;
        if (den >= -1e-6) return 0;
        double o = 0.5 * (l - r) / den;
        return o > 0.5 ? 0.5 : o < -0.5 ? -0.5 : o;
    }
}
