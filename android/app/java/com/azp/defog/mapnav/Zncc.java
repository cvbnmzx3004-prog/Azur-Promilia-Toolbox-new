package com.azp.defog.mapnav;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 带掩码的零均值归一化互相关（masked ZNCC）：模板是圆盘形的一组点，在底图上逐位置求相关系数。
 *
 * 为什么用 ZNCC：
 *   · 零均值：白天 / 夜晚、亮度滑块、视野扇形造成的整体变亮不影响得分；
 *   · 归一化：得分在 -1 ~ 1，阈值不随画面对比度变化；
 *   · 掩码：模板只含圆盘内、箭头外、非白色图标的点（见 Template）。
 * 纯 Java，不依赖 OpenCV。穷举匹配的代价 = 模板点数 × 候选位置数；全图搜索靠「粗尺度先找候选、细尺度再精修」压下来（见 Locator）。
 */
public final class Zncc {

    private Zncc() { }

    /** 一个匹配结果 */
    public static final class Peak {
        public int x, y;              // 圆心在底图上的整数位置
        public double sx, sy;         // 亚像素位置
        public double score;          // ZNCC，-1 ~ 1
        public double second = -1;    // 离最佳点足够远的次优峰得分（衡量「是不是唯一」）；没有就是 -1
        /**
         * 峰值旁瓣比（peak-to-sidelobe ratio）：(峰值 − 窗口内其余得分的均值) / 其余得分的标准差。
         * 比「绝对得分」更能区分「真的对上了」和「在一大堆候选里挑了个最大的」：窗口越大，随机挑出的最大值越高，
         * 但它离均值的标准差倍数大致不变（约 4~5），真正对上的峰是 8 以上。窗口里有效点太少时是 0。
         */
        public double psr;
        @Override public String toString() {
            return String.format("(%.1f,%.1f) %.3f 次优 %.3f", sx, sy, score, second);
        }
    }

    /** 底图局部方差太小（纯色）时的得分：不可信 */
    static final double FLAT = -2;

    static int[] offsets(Template t, int bw) {
        int[] off = new int[t.n];
        for (int k = 0; k < t.n; k++) off[k] = t.dy[k] * bw + t.dx[k];
        return off;
    }

    private static double scoreAt(float[] bv, int[] off, Template t, int c) {
        double sb = 0, sbb = 0, sbt = 0;
        final float[] tv = t.tv;
        final int n = t.n;
        for (int k = 0; k < n; k++) {
            float x = bv[c + off[k]];
            sb += x; sbb += (double) x * x; sbt += tv[k] * x;
        }
        double var = sbb - sb * sb / n;
        if (var < 0.25 * n) return FLAT;          // 亮度标准差不到 0.5：纯色，没有信息
        return sbt / (t.norm * Math.sqrt(var));
    }

    /** 单点得分；圆心放在这里模板会越界时返回 FLAT */
    public static double score(Plane b, Template t, int cx, int cy) {
        if (cx < t.r || cy < t.r || cx >= b.w - t.r || cy >= b.h - t.r) return FLAT;
        return scoreAt(b.v, offsets(t, b.w), t, cy * b.w + cx);
    }

    /** 候选圆心的合法范围和窗口 → 得分图。返回 {x0,y0,w,h} 实际用到的窗口；scores 按窗口行排列 */
    private static final class Scan {
        int x0, y0, w, h;
        float[] s;
    }

    private static Scan scan(Plane b, Template t, int x0, int y0, int x1, int y1) {
        x0 = Math.max(x0, t.r); y0 = Math.max(y0, t.r);
        x1 = Math.min(x1, b.w - 1 - t.r); y1 = Math.min(y1, b.h - 1 - t.r);
        Scan sc = new Scan();
        if (x1 < x0 || y1 < y0) { sc.w = 0; sc.h = 0; sc.s = new float[0]; return sc; }
        sc.x0 = x0; sc.y0 = y0; sc.w = x1 - x0 + 1; sc.h = y1 - y0 + 1;
        sc.s = new float[sc.w * sc.h];
        int[] off = offsets(t, b.w);
        for (int y = 0; y < sc.h; y++) {
            int row = (y0 + y) * b.w;
            for (int x = 0; x < sc.w; x++) sc.s[y * sc.w + x] = (float) scoreAt(b.v, off, t, row + x0 + x);
        }
        return sc;
    }

    private static Peak peakOf(Scan sc, int ix, int iy) {
        Peak p = new Peak();
        p.x = sc.x0 + ix; p.y = sc.y0 + iy;
        p.score = sc.s[iy * sc.w + ix];
        p.sx = p.x; p.sy = p.y;
        // 亚像素：在最佳点的十字邻域上各拟合一条抛物线；邻点不可信（纯色）或在窗口边上就不修
        if (ix > 0 && ix < sc.w - 1) {
            double l = sc.s[iy * sc.w + ix - 1], c = p.score, r = sc.s[iy * sc.w + ix + 1];
            if (l > FLAT + 1 && r > FLAT + 1) p.sx += parabola(l, c, r);
        }
        if (iy > 0 && iy < sc.h - 1) {
            double u = sc.s[(iy - 1) * sc.w + ix], c = p.score, d = sc.s[(iy + 1) * sc.w + ix];
            if (u > FLAT + 1 && d > FLAT + 1) p.sy += parabola(u, c, d);
        }
        return p;
    }

    /** 峰旁瓣比：统计窗口里除「峰周围 (2·ex+1)² 一块」之外所有有效得分的均值和标准差 */
    private static double psrOf(Scan sc, int ix, int iy, int ex) {
        double sum = 0, sq = 0;
        long n = 0;
        for (int y = 0; y < sc.h; y++) {
            boolean nearY = Math.abs(y - iy) <= ex;
            for (int x = 0; x < sc.w; x++) {
                if (nearY && Math.abs(x - ix) <= ex) continue;
                float v = sc.s[y * sc.w + x];
                if (v <= FLAT + 1) continue;
                sum += v; sq += (double) v * v; n++;
            }
        }
        if (n < 30) return 0;
        double mean = sum / n, var = sq / n - mean * mean;
        if (var < 1e-8) return 0;
        return (sc.s[iy * sc.w + ix] - mean) / Math.sqrt(var);
    }

    private static double parabola(double l, double c, double r) {
        double den = l - 2 * c + r;
        if (den >= -1e-9) return 0;               // 不是尖峰
        double o = 0.5 * (l - r) / den;
        return Math.max(-0.5, Math.min(0.5, o));
    }

    /**
     * 在 [x0..x1]×[y0..y1]（圆心坐标，含端点）里穷举，返回最佳点；
     * second = 距最佳点超过 excl 像素（切比雪夫距离）的位置里的最高分。
     */
    public static Peak search(Plane b, Template t, int x0, int y0, int x1, int y1, int excl) {
        Scan sc = scan(b, t, x0, y0, x1, y1);
        if (sc.w == 0) return null;
        int bi = -1;
        float best = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < sc.s.length; i++) if (sc.s[i] > best) { best = sc.s[i]; bi = i; }
        if (best <= FLAT + 1) return null;
        int ix = bi % sc.w, iy = bi / sc.w;
        Peak p = peakOf(sc, ix, iy);
        double sec = -1;
        for (int y = 0; y < sc.h; y++) {
            boolean farY = Math.abs(y - iy) > excl;
            for (int x = 0; x < sc.w; x++) {
                if (!farY && Math.abs(x - ix) <= excl) continue;
                float v = sc.s[y * sc.w + x];
                if (v > sec) sec = v;
            }
        }
        p.second = sec;
        p.psr = psrOf(sc, ix, iy, Math.max(4, excl + 2));
        return p;
    }

    /**
     * 带先验的局部搜索：最大化 score − lambda·(距预测点的距离 / 窗口半径)²。
     * 岸线、长直路这类「沿线方向几乎一样」的画面，得分沿着线是一条脊，纯看得分会在脊上随机滑动；
     * 加一个很小的「离预测点越远越扣分」，脊上就会选最靠近预测的那个点，而不影响真正尖锐的峰。
     * 返回的 score 仍是原始 ZNCC（不含惩罚）。
     */
    public static Peak searchPrior(Plane b, Template t, int x0, int y0, int x1, int y1, int excl,
                                   double px, double py, double lambda) {
        Scan sc = scan(b, t, x0, y0, x1, y1);
        if (sc.w == 0) return null;
        double rad = Math.max(1.0, Math.max(x1 - x0, y1 - y0) / 2.0);
        int bi = -1;
        double best = Double.NEGATIVE_INFINITY;
        for (int y = 0; y < sc.h; y++) {
            for (int x = 0; x < sc.w; x++) {
                float v = sc.s[y * sc.w + x];
                if (v <= FLAT + 1) continue;
                double dx = (sc.x0 + x - px) / rad, dy = (sc.y0 + y - py) / rad;
                double adj = v - lambda * (dx * dx + dy * dy);
                if (adj > best) { best = adj; bi = y * sc.w + x; }
            }
        }
        if (bi < 0) return null;
        int ix = bi % sc.w, iy = bi / sc.w;
        Peak p = peakOf(sc, ix, iy);
        double sec = -1;
        for (int y = 0; y < sc.h; y++) {
            boolean farY = Math.abs(y - iy) > excl;
            for (int x = 0; x < sc.w; x++) {
                if (!farY && Math.abs(x - ix) <= excl) continue;
                float v = sc.s[y * sc.w + x];
                if (v > sec) sec = v;
            }
        }
        p.second = sec;
        p.psr = psrOf(sc, ix, iy, Math.max(4, excl + 2));
        return p;
    }

    /** 前 k 个互相分开（切比雪夫距离 > nms）的峰，得分从高到低。粗尺度全图搜索用。 */
    public static List<Peak> topK(Plane b, Template t, int x0, int y0, int x1, int y1, int k, int nms) {
        Scan sc = scan(b, t, x0, y0, x1, y1);
        List<Peak> out = new ArrayList<Peak>();
        if (sc.w == 0) return out;
        for (int round = 0; round < k; round++) {
            int bi = -1;
            float best = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < sc.s.length; i++) if (sc.s[i] > best) { best = sc.s[i]; bi = i; }
            if (bi < 0 || best <= FLAT + 1) break;
            int ix = bi % sc.w, iy = bi / sc.w;
            Peak pk = peakOf(sc, ix, iy);
            if (round == 0) pk.psr = psrOf(sc, ix, iy, Math.max(4, nms));
            out.add(pk);
            for (int y = Math.max(0, iy - nms); y <= Math.min(sc.h - 1, iy + nms); y++) {
                for (int x = Math.max(0, ix - nms); x <= Math.min(sc.w - 1, ix + nms); x++) sc.s[y * sc.w + x] = (float) FLAT;
            }
        }
        return out;
    }

    /**
     * 截尾精修：在 (cx,cy) 处算每个模板点的标准化残差，丢掉残差最大的 (1-keep) 部分
     * （盖在地形上的彩色图标、视野扇形、任务标记都会落在这一部分），再在 ±win 里重新找最佳位置。
     * 返回的 score 是「只看剩下那部分点」的相关系数，会比完整得分高，阈值要分开定。
     */
    public static Peak refineTrimmed(Plane b, Template t, int cx, int cy, double keep, int win) {
        if (cx < t.r || cy < t.r || cx >= b.w - t.r || cy >= b.h - t.r) return null;
        int[] off = offsets(t, b.w);
        int c = cy * b.w + cx;
        double sb = 0, sbb = 0;
        for (int k = 0; k < t.n; k++) { float x = b.v[c + off[k]]; sb += x; sbb += (double) x * x; }
        double mean = sb / t.n, var = sbb / t.n - mean * mean;
        if (var < 0.25) return null;
        double sdB = Math.sqrt(var);
        float[] res = new float[t.n];
        for (int k = 0; k < t.n; k++) {
            double tz = t.tv[k] / t.sigma, bz = (b.v[c + off[k]] - mean) / sdB;
            res[k] = (float) ((tz - bz) * (tz - bz));
        }
        float[] sorted = res.clone();
        Arrays.sort(sorted);
        float thr = sorted[Math.min(sorted.length - 1, (int) Math.floor(keep * sorted.length))];
        boolean[] kept = new boolean[t.n];
        for (int k = 0; k < t.n; k++) kept[k] = res[k] <= thr;
        Template t2 = t.subset(kept);
        if (t2 == null) return null;
        return search(b, t2, cx - win, cy - win, cx + win, cy + win, 2);
    }
}
