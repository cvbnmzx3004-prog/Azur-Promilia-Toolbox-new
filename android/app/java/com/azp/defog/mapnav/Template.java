package com.azp.defog.mapnav;

import com.azp.defog.vision.Frame;

/**
 * 从一帧里切出来的「小地图模板」：圆盘内、箭头外的那些像素，已换算到底图的像素尺度，并去了均值。
 *
 * 模板只保存「参与匹配的像素」的下标和值（圆盘形，不是方块），匹配时只对这些点求和，
 * 所以被遮掉的中心、边缘渐隐、白色图标都不会进入计算。
 */
public final class Template {

    /** 一帧的亮度 + 积分图 + 「像素是不是白色图标」，同一帧要切粗细两个尺度的模板时只算一次 */
    public static final class Source {
        final Plane lum;
        final double[] integral;
        final boolean[] white;
        final int x0, y0, srcW, srcH;

        /** 不做高通（自检里直接比亮度时用） */
        public Source(Frame f) {
            this(f, 0);
        }

        /** hpU > 0：先做半径 hpU·u 的高通（见 Plane.highPass），之后切模板、算纹理强度都在高通后的图上 */
        public Source(Frame f, double hpU) {
            Plane raw = Plane.fromArgb(f.px, f.w, f.h);
            int rad = (int) Math.round(hpU * (f.srcH / 720.0));
            this.lum = rad >= 1 ? raw.highPass(rad) : raw;
            this.integral = lum.integral();
            this.white = new boolean[f.w * f.h];
            for (int i = 0; i < white.length; i++) {
                int c = f.px[i];
                int mn = Math.min((c >> 16) & 0xFF, Math.min((c >> 8) & 0xFF, c & 0xFF));
                white[i] = mn >= 225;       // 近白色：界面图标（房子、书、袋子）的颜色，地形里不会有
            }
            this.x0 = f.x0; this.y0 = f.y0; this.srcW = f.srcW; this.srcH = f.srcH;
        }
    }

    public final int r;               // 半径（底图像素）
    public final int n;               // 参与匹配的像素数
    public final int[] dx, dy;        // 相对圆心的偏移
    public final float[] tv;          // 去均值后的亮度
    public final double norm;         // sqrt(Σ tv²)
    public final double sigma;        // 亮度标准差（纹理强度），太小说明画面几乎是纯色，定位没有依据

    private Template(int r, int n, int[] dx, int[] dy, float[] tv, double norm, double sigma) {
        this.r = r; this.n = n; this.dx = dx; this.dy = dy; this.tv = tv; this.norm = norm; this.sigma = sigma;
    }

    /**
     * @param pxPerU 底图上 1u（屏幕 720 高时的 1 像素）对应多少个底图像素：由底图和小地图的比例标定得到（见 BaseMap.mmScale）
     * @return 可用像素太少（帧范围没盖住圆盘）时返回 null
     */
    public static Template build(Source s, MiniMapGeometry g, double pxPerU) {
        double u = s.srcH / 720.0;
        int r = (int) Math.floor(g.matchR * pxPerU);
        double ra = g.arrowR * pxPerU;
        double win = Math.max(1.0, u / pxPerU);          // 一个底图像素对应屏幕上多宽
        int side = Math.max(1, (int) Math.round(win));
        double halfSpan = (side - 1) / 2.0;                // 窗口中心到第一个像素中心的距离
        int cap = (2 * r + 1) * (2 * r + 1);
        int[] dx = new int[cap], dy = new int[cap];
        float[] val = new float[cap];
        int n = 0;
        int w = s.lum.w, h = s.lum.h, iw = w + 1;
        double sum = 0;
        for (int j = -r; j <= r; j++) {
            for (int i = -r; i <= r; i++) {
                double d2 = (double) i * i + (double) j * j;
                if (d2 > (double) r * r || d2 < ra * ra) continue;
                double sx = (g.cx + i / pxPerU) * u - s.x0;
                double sy = (g.cy + j / pxPerU) * u - s.y0;
                int a0 = (int) Math.round(sx - halfSpan), b0 = (int) Math.round(sy - halfSpan);
                int a1 = a0 + side, b1 = b0 + side;
                if (a0 < 0 || b0 < 0 || a1 > w || b1 > h) continue;
                int cxp = Math.min(w - 1, Math.max(0, (int) Math.round(sx)));
                int cyp = Math.min(h - 1, Math.max(0, (int) Math.round(sy)));
                if (s.white[cyp * w + cxp]) continue;
                double area = (double) (a1 - a0) * (b1 - b0);
                double t = s.integral[b1 * iw + a1] - s.integral[b0 * iw + a1]
                        - s.integral[b1 * iw + a0] + s.integral[b0 * iw + a0];
                float v = (float) (t / area);
                dx[n] = i; dy[n] = j; val[n] = v; sum += v; n++;
            }
        }
        if (n < 40) return null;
        float mean = (float) (sum / n);
        double ss = 0;
        for (int k = 0; k < n; k++) { val[k] -= mean; ss += (double) val[k] * val[k]; }
        return new Template(r, n, java.util.Arrays.copyOf(dx, n), java.util.Arrays.copyOf(dy, n),
                java.util.Arrays.copyOf(val, n), Math.sqrt(ss), Math.sqrt(ss / n));
    }

    /** 任意点集构造（大地图校准用）：vals 是采样好的亮度，内部去均值并算 norm/sigma */
    public static Template ofPoints(int r, int[] dx, int[] dy, float[] vals) {
        int n = vals.length;
        float mean = 0; for (int i = 0; i < n; i++) mean += vals[i]; mean /= n;
        float[] tv = new float[n]; double ss = 0;
        for (int i = 0; i < n; i++) { tv[i] = vals[i] - mean; ss += tv[i] * tv[i]; }
        return new Template(r, n, dx, dy, tv, Math.sqrt(ss), Math.sqrt(ss / n));
    }

    /** 只保留 keep[k]==true 的像素，重新去均值（截尾精修用） */
    Template subset(boolean[] keep) {
        int m = 0;
        for (boolean b : keep) if (b) m++;
        if (m < 40) return null;
        int[] ndx = new int[m], ndy = new int[m];
        float[] nv = new float[m];
        double sum = 0;
        int p = 0;
        // 还原未去均值的值不可得，但去均值只是整体平移：子集上重新去均值即可
        for (int k = 0; k < n; k++) if (keep[k]) { ndx[p] = dx[k]; ndy[p] = dy[k]; nv[p] = tv[k]; sum += tv[k]; p++; }
        float mean = (float) (sum / m);
        double ss = 0;
        for (int k = 0; k < m; k++) { nv[k] -= mean; ss += (double) nv[k] * nv[k]; }
        return new Template(r, m, ndx, ndy, nv, Math.sqrt(ss), Math.sqrt(ss / m));
    }
}
