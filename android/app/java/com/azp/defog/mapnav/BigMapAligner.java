package com.azp.defog.mapnav;

import com.azp.defog.vision.Frame;

import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * 「大地图校准」：游戏里打开冒险地图时，用屏幕上的地形和底图对齐，给位置一个很准的锚点。
 *
 * 为什么重写（旧版在 12 月 22 日的实机录屏里 9 帧只对上 1 帧，每次要跑 25~33 秒）：
 *   旧版先在缩小 12 倍的底图上、只用屏幕中间一小块筛缩放和位置。半径 5u 的高通本来就只留细节，再缩 12 倍，
 *   细节几乎全没了：正确缩放在这一关的旁瓣比只有 4.8，和错误缩放（4~5.8）分不开，第一关就被淘汰，后面的精修根本没机会跑。
 *
 * 现在的做法：
 *   · 底图缩到 512×512（野外 8 倍、村庄 4 倍），高通在这个尺度上做，屏幕也按候选缩放折算到同一个网格；
 *   · 模板用整个屏幕（去掉图标、文字、按钮和工具自己的浮窗），和整张底图做带掩码的归一化互相关，用 FFT 一次算完所有位置，
 *     所以不需要先验位置，也不需要「先粗筛再精修」；
 *   · 实录逐秒抽的 71 张大地图画面全部对上、没有认错地图：对上时旁瓣比 11.6~97，没对上的（别的地图、不是地图）最高 7.7；
 *   · 缩放先试上次成功的和游戏默认的那几个，通常一次就中；都不中才按 4% 间隔从最小缩放扫到 4.7 倍（偏 2% 仍认得出）。
 *
 * 角色位置优先用画面里的角色箭头（BigMapArrow），找不到箭头才退回「镜头中心」并考虑相机夹边（anchor）。
 * 纯 Java，不依赖 android.*。
 */
public final class BigMapAligner {

    public static final class Result {
        public final double score, psr, margin, scale;
        /** 屏幕中心在底图上的位置（底图像素，亚像素） */
        public final double centerX, centerY;
        /** 角色位置（底图像素）：有箭头就是箭头的位置，否则是镜头中心（考虑夹边，见 anchor()） */
        public final double baseX, baseY;
        public final boolean clampX, clampY;
        public final boolean strong, global;
        public final int points;
        /** 画面里的角色箭头；null = 没找到 */
        public final BigMapArrow arrow;

        Result(double score, double psr, double margin, double scale, double cx, double cy, double bx, double by,
               boolean clampX, boolean clampY, boolean strong, boolean global, int points, BigMapArrow arrow) {
            this.score = score; this.psr = psr; this.margin = margin; this.scale = scale;
            this.centerX = cx; this.centerY = cy; this.baseX = bx; this.baseY = by;
            this.clampX = clampX; this.clampY = clampY; this.strong = strong; this.global = global; this.points = points;
            this.arrow = arrow;
        }

        /** 位置是从角色箭头直接读出来的：不受拖动地图 / 相机夹边影响 */
        public boolean fromArrow() { return arrow != null && !arrow.edge; }

        @Override public String toString() {
            return String.format("缩放 %.3f 底图(%.1f,%.1f)%s 得分 %.2f 旁瓣 %.1f 领先 %.2f 点数 %d%s", scale, baseX, baseY,
                    fromArrow() ? "[箭头]" : (clampX || clampY) ? "[夹边" + (clampX ? "x" : "") + (clampY ? "y" : "") + "]" : "[镜头中心]",
                    score, psr, margin, points, arrow != null && arrow.edge ? "，角色在画面外" : "");
        }
    }

    // ---- 参数（用真机画面定的；见 docs/大地图自动校准与识别频率.md） ----
    private static final int N = BigMapSpectrum.N;
    /** 缩放范围：相对「整张贴图铺满屏幕宽度」的倍数 */
    static final double ZOOM_LO = 0.985, ZOOM_HI = 4.75, ZOOM_STEP = 1.04;
    /** 采用的门槛；错误匹配实测最高 旁瓣比 7.7 */
    static final double MIN_SCORE = 0.20, MIN_PSR = 10, MIN_MARGIN = 0.08;
    /** 到这个程度就不用再试别的缩放了 */
    static final double SURE_SCORE = 0.25, SURE_PSR = 12, SURE_MARGIN = 0.12;
    /** 旧接口用的先验窗口半径（底图像素）：现在只影响「没有箭头时先验怎么用」 */
    public static final double DEFAULT_RADIUS = 660;

    /** 调试输出（电脑上的离线工具用，产品里保持 false） */
    public static boolean debug = false;

    private BigMapAligner() { }

    // ------------------------------------------------------------ 对外

    private static final WeakHashMap<BaseMap, BigMapSpectrum> CACHE = new WeakHashMap<BaseMap, BigMapSpectrum>();

    private static synchronized BigMapSpectrum spectrum(BaseMap m) {
        BigMapSpectrum s = CACHE.get(m);
        if (s == null) { s = BigMapSpectrum.of(m); CACHE.put(m, s); }
        return s;
    }

    public static Result align(Frame f, BaseMap map, double predBaseX, double predBaseY) {
        return align(f, map, predBaseX, predBaseY, 0, null);
    }

    /**
     * @param predBaseX 先验位置（底图像素）；NaN = 没有。只在「没找到箭头、镜头又被地图边缘夹住」时用得上
     * @param hintScale 上一次成功的缩放（屏幕像素/底图像素），0 = 没有
     * @param masks     屏幕上被盖住的矩形（占宽高的比例 {左,上,右,下}，比如工具自己的浮窗），可为 null
     */
    public static Result align(Frame f, BaseMap map, double predBaseX, double predBaseY, double hintScale, float[][] masks) {
        if (map == null) return null;
        Screen s = Screen.of(f, masks);
        return s == null ? null : s.align(spectrum(map), predBaseX, predBaseY, hintScale, true);
    }

    /** 没有先验 */
    public static Result alignGlobal(Frame f, BaseMap map, double hintScale, float[][] masks) {
        return align(f, map, Double.NaN, Double.NaN, hintScale, masks);
    }

    /** 这张画面下游戏允许的最小缩放（屏幕像素 / 底图像素）：整张贴图铺满屏幕宽度 */
    public static double minScale(int srcW, int side) {
        return srcW / (double) side;
    }

    /**
     * 刚打开大地图时的默认缩放（屏幕像素 / 底图像素）。量自 1612×720 的画面：新芽山谷 1.288、弗利斯 1.491；夏露露村见过 0.787 和 0.902。
     * 别的屏幕比例上游戏按屏高还是按屏宽算不清楚，两种都给；不对也没关系，后面会扫全部缩放。
     */
    static double[] defaultScales(String id, int side, int w, int h) {
        double[] k = "xinaya".equals(id) ? new double[]{1.288} : "fulisi".equals(id) ? new double[]{1.491}
                : "shalulu".equals(id) ? new double[]{0.787, 0.902} : new double[0];
        double side0 = "shalulu".equals(id) ? 2048 : 4096;
        double[] out = new double[k.length * 2];
        for (int i = 0; i < k.length; i++) {
            out[2 * i] = k[i] * side0 / side * h / 720.0;
            out[2 * i + 1] = k[i] * side0 / side * w / 1612.0;
        }
        return out;
    }

    /**
     * 相机夹边后的角色位置（没找到箭头时用）。相机中心被限制在 [半视口, 边长 − 半视口]；
     * 被夹住的方向上屏幕中心不是角色，角色只能在夹住的那一侧，取先验在可行范围内的值（先验不可用就取屏幕中心）。
     */
    public static double[] anchor(double cx, double cy, double scale, int srcW, int srcH, int side,
                                  double priorX, double priorY, boolean[] clampedOut) {
        double hx = srcW / 2.0 / scale, hy = srcH / 2.0 / scale;
        if (clampedOut != null && clampedOut.length >= 2) {
            clampedOut[0] = isClamped(cx, hx, side);
            clampedOut[1] = isClamped(cy, hy, side);
        }
        return new double[]{anchor1(cx, hx, side, priorX), anchor1(cy, hy, side, priorY)};
    }

    private static final double CLAMP_TOL = 4.0;

    static boolean isClamped(double c, double half, int side) {
        return 2 * half >= side - 2 * CLAMP_TOL || c <= half + CLAMP_TOL || c >= side - half - CLAMP_TOL;
    }

    private static double anchor1(double c, double half, int side, double prior) {
        if (Double.isNaN(prior)) return c;
        if (2 * half >= side - 2 * CLAMP_TOL) return Math.max(0, Math.min(side, prior));   // 视口比整张图还宽：完全由先验决定
        if (c <= half + CLAMP_TOL) return Math.min(prior, c);        // 夹在小端：角色在 c 的更小一侧
        if (c >= side - half - CLAMP_TOL) return Math.max(prior, c); // 夹在大端
        return c;
    }

    // ------------------------------------------------------------ 一屏画面

    /** 一屏画面的预处理结果：可以依次拿去和几张底图比（亮度、掩码、箭头只算一次）。不要多线程同时用 */
    public static final class Screen {
        private final int w, h, step;
        private final double u;
        private final float[] lum;          // NaN = 不参与（图标 / 文字 / 按钮 / 浮窗）
        public final BigMapArrow arrow;
        private final Fft2 fft = new Fft2(N);
        private final float[] cv = new float[N * N], ck = new float[N * N];
        private final float[] ar = new float[N * N], ai = new float[N * N], br = new float[N * N], bi = new float[N * N];
        private final float[] cr = new float[N * N], ci = new float[N * N], z = new float[N * N];

        /** 不是整屏、太小：返回 null */
        public static Screen of(Frame f, float[][] masks) {
            if (f == null || f.px == null || f.w != f.srcW || f.h != f.srcH || f.w < 320 || f.h < 300) return null;
            return new Screen(f, masks);
        }

        private Screen(Frame f, float[][] masks) {
            w = f.w; h = f.h; u = h / 720.0;
            step = h >= 1300 ? 2 : 1;
            arrow = BigMapArrow.find(f, masks);
            lum = new float[w * h];
            final int top = (int) (79 * u), bot = (int) (691 * u), left = (int) (32 * u), right = (int) (w - 177 * u);
            for (int y = 0; y < h; y++) {
                boolean rowOff = y < top || y >= bot;
                for (int x = 0; x < w; x++) {
                    int i = y * w + x, c = f.px[i], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                    int mn = Math.min(r, Math.min(g, b)), mx = Math.max(r, Math.max(g, b));
                    boolean off = rowOff || x < left || x >= right               // 顶栏 / 底栏 / 右侧按钮
                            || (y < 173 * u && x < 387 * u)                        // 左上：标题、世界等级
                            || (y >= 518 * u && (x < 210 * u || x >= w - 322 * u)) // 左下 / 右下的入口
                            || mn >= 190                                          // 白字 / 白图标
                            || (mx >= 210 && mx - mn > 90)                        // 高饱和彩色图标
                            || (r < 45 && g < 50 && b < 70 && b >= g);            // 深蓝面板
                    lum[i] = off ? Float.NaN : 0.299f * r + 0.587f * g + 0.114f * b;
                }
            }
            if (masks != null) for (float[] m : masks) {
                if (m == null || m.length < 4) continue;
                int x0 = Math.max(0, (int) (m[0] * w)), x1 = Math.min(w, (int) Math.ceil(m[2] * w));
                int y0 = Math.max(0, (int) (m[1] * h)), y1 = Math.min(h, (int) Math.ceil(m[3] * h));
                for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) lum[y * w + x] = Float.NaN;
            }
        }

        /** @param full false = 只试上次成功的和默认的几个缩放（很快）；true = 都不中就扫全部缩放 */
        public Result align(BigMapSpectrum sp, double priorX, double priorY, double hintScale, boolean full) {
            double lo = minScale(w, sp.side) * ZOOM_LO, hi = minScale(w, sp.side) * ZOOM_HI;
            List<Double> tried = new ArrayList<Double>();
            Cand best = null;
            if (hintScale >= lo * 0.98 && hintScale <= hi * 1.02) best = better(best, tryScale(sp, hintScale, tried));
            if (!sure(best)) for (double s : defaultScales(sp.id, sp.side, w, h)) {
                if (s >= lo * 0.98 && s <= hi * 1.02) best = better(best, tryScale(sp, s, tried));
                if (sure(best)) break;
            }
            boolean swept = !sure(best) && full;
            if (swept) for (double s = lo; s <= hi; s *= ZOOM_STEP) {
                best = better(best, tryScale(sp, s, tried));
                if (sure(best)) break;
            }
            if (best == null || best.psr < MIN_PSR * 0.8) return null;

            // 扫出来的第一个「够好」可能只是真峰旁边的小坡（平缓地形上见过偏 6%）：附近 ±12% 看一遍，取最高分
            if (swept) {
                double s0 = best.scale;
                for (int i = -6; i <= 6; i++) {
                    if (i == 0) continue;
                    Cand c = match(sp, s0 * (1 + 0.02 * i));
                    if (c != null && c.score > best.score) best = c;
                }
            }

            // 缩放收窄：先走到峰所在的 2%，再到 0.7%（偏 2% 分数明显掉，峰很尖）
            for (double d : new double[]{0.02, 0.007}) {
                for (int i = 0; i < 6; i++) {
                    Cand a = match(sp, best.scale * (1 - d)), b = match(sp, best.scale * (1 + d));
                    Cand m = a != null && (b == null || a.score >= b.score) ? a : b;
                    if (m == null || m.score <= best.score) break;
                    best = m;
                }
            }
            if (best.score < MIN_SCORE || best.psr < MIN_PSR || best.margin < MIN_MARGIN) return null;

            boolean[] clamped = new boolean[2];
            double[] a = anchor(best.x, best.y, best.scale, w, h, sp.side, priorX, priorY, clamped);
            if (arrow != null && !arrow.edge) {
                a[0] = best.x + (arrow.x + 0.5 - w / 2.0) / best.scale;
                a[1] = best.y + (arrow.y + 0.5 - h / 2.0) / best.scale;
            }
            return new Result(best.score, best.psr, best.margin, best.scale, best.x, best.y, a[0], a[1],
                    clamped[0], clamped[1], sure(best), Double.isNaN(priorX), best.n, arrow);
        }

        private Cand tryScale(BigMapSpectrum sp, double s, List<Double> tried) {
            for (double o : tried) if (Math.abs(Math.log(s / o)) < 0.012) return null;
            tried.add(s);
            Cand c = match(sp, s);
            if (debug && c != null) System.out.printf("  %s s=%.3f %.3f / %.1f / %.3f (%.0f,%.0f)%n", sp.id, s, c.score, c.psr, c.margin, c.x, c.y);
            return c;
        }

        /** 一个缩放：屏幕折算到底图网格 → 掩码高通 → 和整张底图做归一化互相关 → 最高峰 */
        private Cand match(BigMapSpectrum sp, double scale) {
            final double q = scale * sp.cf;                                  // 一格 = 多少屏幕像素
            final int rx = Math.min(N / 2 - 1, (int) (w / 2.0 / q)), ry = Math.min(N / 2 - 1, (int) (h / 2.0 / q));
            final int tw = 2 * rx + 1, th = 2 * ry + 1;
            java.util.Arrays.fill(cv, 0, tw * th, 0f);
            java.util.Arrays.fill(ck, 0, tw * th, 0f);
            int[] col = new int[w];
            for (int x = 0; x < w; x += step) col[x] = (int) Math.floor((x + 0.5 - w / 2.0) / q + 0.5) + rx;
            for (int y = 0; y < h; y += step) {
                int j = (int) Math.floor((y + 0.5 - h / 2.0) / q + 0.5) + ry;
                if (j < 0 || j >= th) continue;
                int o = j * tw, row = y * w;
                for (int x = 0; x < w; x += step) {
                    float v = lum[row + x];
                    int i = col[x];
                    if (v != v || i < 0 || i >= tw) continue;
                    cv[o + i] += v; ck[o + i]++;
                }
            }
            final double full = q * q / (step * step);
            for (int i = 0; i < tw * th; i++) {
                if (ck[i] > 0.5 * full) { cv[i] /= ck[i]; ck[i] = 1; } else { cv[i] = 0; ck[i] = 0; }
            }
            float[] t = BigMapSpectrum.highPass(cv, ck, tw, th, BigMapSpectrum.HP);
            int n = 0;
            double sum = 0;
            for (int i = 0; i < tw * th; i++) if (ck[i] > 0) { n++; sum += t[i]; }
            if (n < 500) return null;
            double mean = sum / n, ss = 0;
            for (int i = 0; i < tw * th; i++) if (ck[i] > 0) { t[i] -= mean; ss += (double) t[i] * t[i]; }
            if (ss < 0.6 * 0.6 * n) return null;                             // 几乎纯色（加载中 / 黑屏）

            // 模板放到环形坐标上（中心在 0,0），实部 = 模板，虚部 = 掩码：一次 FFT 出两个谱
            java.util.Arrays.fill(ar, 0f); java.util.Arrays.fill(ai, 0f);
            for (int y = 0; y < th; y++) {
                int o = ((y - ry) & (N - 1)) * N;
                for (int x = 0; x < tw; x++) {
                    int i = y * tw + x;
                    if (ck[i] > 0) { int p = o + ((x - rx) & (N - 1)); ar[p] = t[i]; ai[p] = 1f; }
                }
            }
            fft.transform(ar, ai, false);
            final float[] zr = sp.re, zi = sp.im;
            for (int y = 0; y < N; y++) {
                int yn = (-y) & (N - 1);
                for (int x = 0; x < N; x++) {
                    int i = y * N + x, j = yn * N + ((-x) & (N - 1));
                    // 拆出 H = FFT(h)、G = FFT(h²)、T = FFT(模板)、M = FFT(掩码)
                    float hr = (zr[i] + zr[j]) * .5f, hi = (zi[i] - zi[j]) * .5f, gr = (zi[i] + zi[j]) * .5f, gi = (zr[j] - zr[i]) * .5f;
                    float tr = (ar[i] + ar[j]) * .5f, ti = (ai[i] - ai[j]) * .5f, mr = (ai[i] + ai[j]) * .5f, mi = (ar[j] - ar[i]) * .5f;
                    // 互相关 = 底图谱 × 模板谱的共轭；两个实数结果装进一个复数：b = Σ模板·h + i·Σ掩码·h，c = Σ掩码·h²
                    float pr = hr * tr + hi * ti, pi = hi * tr - hr * ti;
                    float sr = hr * mr + hi * mi, si = hi * mr - hr * mi;
                    br[i] = pr - si; bi[i] = pi + sr;
                    cr[i] = gr * mr + gi * mi; ci[i] = gi * mr - gr * mi;
                }
            }
            fft.transform(br, bi, true);
            fft.transform(cr, ci, true);
            final double st = Math.sqrt(ss);
            int bestI = -1, cnt = 0;
            float bestZ = -9;
            double zs = 0, zz = 0;
            for (int i = 0; i < N * N; i++) {
                double var = cr[i] - (double) bi[i] * bi[i] / n;
                if (var < 0.09 * n) { z[i] = -2; continue; }                   // 底图这一片没有纹理
                float v = (float) (br[i] / (st * Math.sqrt(var)));
                z[i] = v; zs += v; zz += (double) v * v; cnt++;
                if (v > bestZ) { bestZ = v; bestI = i; }
            }
            if (bestI < 0 || cnt < 1000) return null;
            int bx = bestI % N, by = bestI / N;
            double zm = zs / cnt, zd = Math.sqrt(Math.max(1e-12, zz / cnt - zm * zm));
            float second = -1;
            for (int y = 0; y < N; y++) {
                int dy = Math.abs(y - by); dy = Math.min(dy, N - dy);
                for (int x = 0; x < N; x++) {
                    if (dy <= 4) { int dx = Math.abs(x - bx); if (Math.min(dx, N - dx) <= 4) continue; }
                    if (z[y * N + x] > second) second = z[y * N + x];
                }
            }
            Cand c = new Cand();
            c.scale = scale; c.score = bestZ; c.n = n; c.psr = (bestZ - zm) / zd; c.margin = bestZ - second;
            c.x = (bx + 0.5 + sub(at(bx - 1, by), bestZ, at(bx + 1, by))) * sp.cf;
            c.y = (by + 0.5 + sub(at(bx, by - 1), bestZ, at(bx, by + 1))) * sp.cf;
            return c;
        }

        private float at(int x, int y) { return z[(y & (N - 1)) * N + (x & (N - 1))]; }
    }

    /** 三点抛物线的峰偏移（格） */
    private static double sub(double l, double c, double r) {
        if (l < -1 || r < -1) return 0;
        double den = l - 2 * c + r;
        return den >= -1e-9 ? 0 : Math.max(-0.5, Math.min(0.5, 0.5 * (l - r) / den));
    }

    private static final class Cand {
        double scale, score, psr, margin, x, y;
        int n;
    }

    private static Cand better(Cand a, Cand b) {
        return a == null ? b : b == null || a.psr >= b.psr ? a : b;
    }

    private static boolean sure(Cand c) {
        return c != null && c.score >= SURE_SCORE && c.psr >= SURE_PSR && c.margin >= SURE_MARGIN;
    }
}
