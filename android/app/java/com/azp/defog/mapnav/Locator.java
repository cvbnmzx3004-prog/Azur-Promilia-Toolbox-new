package com.azp.defog.mapnav;

import com.azp.defog.vision.Frame;

import java.util.List;

/**
 * 小地图 → 底图位置：局部跟踪为主，丢了再全图找回。有状态，一个底图一个实例，只在取帧线程上调用。
 *
 * 流程（对应执行书的「先全图、后局部窗口」）：
 *   1. 把小地图圆盘切成模板（Template）；纹理太弱（纯色）就不定位；
 *   2. 有上一次的位置 → 在「预测位置 ± 窗口」里穷举；得分够就接受；不够就放大窗口再试一次；
 *   3. 还不行（或刚开始、刚传送）→ 全图搜索：粗尺度（缩小 4 倍）找前 8 个候选，再在细尺度精修，取最高分；
 *   4. 接受后做截尾精修，得到亚像素位置和排除了图标 / 视野扇形的得分；
 *   5. 连续 LOST_AFTER 次没结果 → LOST，位置作废。
 *
 * 所有阈值是「暂行值」：来自对 6 段实录的帧间对比和一对「小地图 ↔ 大地图」截图，
 * 没有拿真实底图逐点验收过，M0 拿到底图后要重新校准（见 Params 上的说明和 docs/定位核心.md）。
 */
public final class Locator implements Positioner {

    /** 可调参数。默认值见各字段注释；改它们前先在回归里看分布，不要凭感觉调。 */
    public static final class Params {
        /*
         * 阈值依据（2026-12，真底图：星图项目的新芽山谷 / 弗利斯瓦片拼图，z6，每像素 4 世界单位；小地图比例 1u = 1.370 个底图像素）：
         *   真匹配（骑行 20 帧 @新芽山谷、走路 20 帧 @弗利斯、传送落点 3 帧）：
         *     完整得分 0.38~0.62，去掉图标 / 视野扇形后（截尾精修）0.819~0.915，领先次优 0.159~0.399，粗尺度旁瓣比 10.8~19.7；
         *   假匹配（骑行帧放到弗利斯底图上、走路帧放到新芽山谷底图上、两张底图上的飞行帧各 19 帧、传送过场和村庄帧）：
         *     完整得分 ≤0.40，去掉图标后 ≤0.752，领先 ≤0.126，旁瓣比 ≤12.5。
         * 只有「去掉图标后得分」把真假拉开了（0.752 ↔ 0.819），完整得分和旁瓣比的真假范围是重叠的，所以全图搜索的门槛主要靠它。
         * 样本只有 4 段真匹配、2 张地图，门槛是暂行值，换机型 / 换天气 / 换区域后要重新跑 tools/mapnav-replay 的 glob 模式看分布。
         * 局部跟踪另有「锁定后喂错误帧（别的地图、过场、村庄）」的测试，见 acceptLocal 的注释。
         */
        /**
         * 局部搜索接受的最低完整得分。飞行演示（弗利斯城里，夜间）里升空、爬升那 15 秒真匹配的完整得分是 0.23~0.29、
         * 去图标后 0.68~0.77；放宽到 0.12 / PSR 2 时错误画面（锁定后喂别的地图 / 过场）最高混进 0.14、去图标后最高 0.61。
         * 所以完整得分下限放到 0.20，再加下面「去图标后」一条——两条都过才接受。
         */
        public double acceptLocal = 0.20;
        /** 局部跟踪接受的「去掉图标和视野扇形后」得分下限：真匹配最低 0.68，错误画面最高 0.61，取 0.65 */
        public double acceptLocalTrim = 0.65;
        /**
         * 峰旁瓣比下限（见 Zncc.Peak.psr）。两组实测：
         *   · 用大地图截图当临时底图：对上的 10~20；认错的，局部窗口里 2.7~3.5，全图粗搜 4.3~8.4（窗口越大，随机挑出的最大值越高）；
         *   · 实录相邻帧（同一来源）：走路 13~16、原地转镜头 10~11，骑行最低 4.3、飞行最低 5.2——路和岸线是一条「脊」，
         *     沿着脊的方向得分几乎不变，旁瓣被拉高。
         * 局部跟踪有运动连续性做保护，下限放在 4.0：骑行 / 飞行的真匹配能过，认错的局部窗口（≤3.5）过不了。
         */
        public double psrLocal = 4.0;
        /**
         * 全图搜索的峰旁瓣比下限。真底图上对上的 10.8~19.7，合成地形上对上的 9.4~；认错的最高 12.5（和真匹配重叠，只能做辅助门）。
         * 误报由「去图标后得分 ≥ 0.78、领先次优 ≥ 0.12、旁瓣比 ≥ 7.5、完整得分 ≥ 0.25」四条一起把关，宁可多丢几帧。
         */
        public double psrGlobal = 7.5;
        /** 全图搜索接受的最低完整得分 */
        public double acceptGlobal = 0.25;
        /**
         * 全图搜索接受的「去掉图标和视野扇形后」得分下限（截尾精修后的得分）。真匹配最低 0.819，假匹配最高 0.752，取中间偏下 0.78。
         * 这是全图搜索最主要的一道门：完整得分会被图标和视野扇形拉低（真匹配最低 0.36~0.38，和假匹配的最高 0.40 重叠）。
         */
        public double acceptGlobalTrim = 0.72;
        /** 全图搜索里最佳与次优候选的最小得分差（防止重复纹理：长直路、大片水面）。真匹配 0.159 起，假匹配最高 0.126 */
        public double minMargin = 0.12;
        /** 纹理强度下限（高通后的亮度标准差，0~255）：低于它的画面不定位。实录里最弱的画面（飞行时的大片森林）约 8.9，真实地形都在 9 以上 */
        public double minSigma = 5.0;
        /** 最大移动速度（u/秒），决定局部窗口大小；飞行最快，按实录再校准 */
        public double maxSpeedU = 15;
        /** 连续几次没结果就判 LOST */
        public int lostAfter = 6;
        /** 两次全图搜索之间的最短间隔（毫秒）：全图搜索最贵，找不到也不要每帧都撞 */
        public long globalGapMs = 1500;
        /** 局部搜索里「离预测点越远越扣分」的权重（见 Zncc.searchPrior）：0.03 只够在脊线上选最近的点，不会压过真正的峰 */
        public double priorWeight = 0.03;
        /** 截尾精修保留的点占比 */
        public double trimKeep = 0.8;
        /** 全图搜索粗尺度的缩小倍数 */
        public int coarse = 4;                       // 全图搜索的缩小倍数（合成自检用 4；真机在 MapRuntime 里调到 6）
        /** 全图搜索保留的候选数 */
        public int candidates = 8;
    }

    /** 诊断用：最近一次全图搜索的 {去图标前得分, 去图标后得分, 领先次优多少, 粗尺度旁瓣比}；没搜过是 NaN。回放工具拿它画真假候选的分布 */
    public final double[] lastGlobal = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};

    private final BaseMap map;
    private final MiniMapGeometry geo;
    public final Params params = new Params();

    private boolean have;                 // 有没有位置
    private double lastX, lastY, vx, vy;  // 上一次位置（底图像素）与速度（底图像素/秒）
    private long lastT;
    private int miss;
    private long lastGlobalT = Long.MIN_VALUE / 2;
    private int hintX = -1, hintY = -1, hintR = -1;

    public Locator(BaseMap map, MiniMapGeometry geo) {
        this.map = map; this.geo = geo;
    }

    public void reset() {
        have = false; vx = vy = 0; miss = 0; lastGlobalT = Long.MIN_VALUE / 2;
    }

    /** 直接种一个位置（大地图校准后调用）：下一帧从这里做局部跟踪 */
    public void seed(double x, double y, long now) {
        have = true; lastX = x; lastY = y; vx = 0; vy = 0; lastT = now; miss = 0;
    }

    /** 提示「大概在这附近」（比如刚传送到某个传送点）：下次全图搜索只在这个范围里找；r<=0 取消 */
    public void setHint(int x, int y, int r) {
        hintX = x; hintY = y; hintR = r;
    }

    @Override public Fix update(Frame f, long now) {
        long t0 = System.nanoTime();
        Template.Source src = new Template.Source(f, MiniMapGeometry.HP_U);
        Template fine = Template.build(src, geo, map.mmScale);
        if (fine == null) return fail(now, t0, "取帧没盖住小地图");
        if (fine.sigma < params.minSigma) return fail(now, t0, "画面几乎是纯色，不定位");

        Zncc.Peak p = null;
        boolean global = false;
        double margin = -1, gpsr = 0;
        String why = null;

        Zncc.Peak trimmed = null;
        if (have) {
            double dt = Math.max(0.05, Math.min(3.0, (now - lastT) / 1000.0));
            int px = (int) Math.round(lastX + vx * dt), py = (int) Math.round(lastY + vy * dt);
            int wFull = (int) Math.min(60, Math.ceil(params.maxSpeedU * map.mmScale * dt) + 3);
            int[] ws = { wFull, Math.min(60, (int) Math.round(wFull * 2.5)) };
            for (int wi = 0; wi < ws.length && p == null; wi++) {
                Zncc.Peak q = localCoarse(src, px, py, ws[wi]);
                if (q == null) continue;
                int cf = LOCAL_CF;
                int fx = (int) Math.round(q.sx * cf + cf / 2.0), fy = (int) Math.round(q.sy * cf + cf / 2.0);
                Zncc.Peak fp = Zncc.searchPrior(map.match(), fine, fx - cf - 7, fy - cf - 7, fx + cf + 7, fy + cf + 7, 2, px, py, params.priorWeight);
                trimmed = localTrimOk(fp, fine);
                if (trimmed != null) p = fp;
            }
            if (p != null && p.second > -1) margin = p.score - p.second;
        }
        if (p == null && now - lastGlobalT >= params.globalGapMs) {
            lastGlobalT = now;
            double[] m = new double[3];
            p = globalSearch(src, fine, m);
            global = true;
            margin = m[0]; gpsr = m[1];
            lastGlobal[0] = p == null ? Double.NaN : p.score; lastGlobal[1] = m[2]; lastGlobal[2] = m[0]; lastGlobal[3] = m[1];
            if (p != null && !(p.score >= params.acceptGlobal && m[0] >= params.minMargin && m[1] >= params.psrGlobal
                    && m[2] >= params.acceptGlobalTrim)) {
                why = String.format("全图候选不够可信（得分 %.2f、去图标后 %.2f、领先 %.2f、旁瓣比 %.1f；要求 ≥%.2f / %.2f / %.2f / %.1f）",
                        p.score, m[2], m[0], m[1], params.acceptGlobal, params.acceptGlobalTrim, params.minMargin, params.psrGlobal);
                p = null;
            }
        }
        if (p == null) return fail(now, t0, why != null ? why : global ? "全图没找到候选" : "局部没找到，等下次全图搜索");

        Zncc.Peak r = global ? Zncc.refineTrimmed(map.match(), fine, p.x, p.y, params.trimKeep, 2) : trimmed;
        double sx = p.sx, sy = p.sy, trim = p.score;
        if (r != null && Math.abs(r.sx - p.sx) <= 2.5 && Math.abs(r.sy - p.sy) <= 2.5) {
            sx = r.sx; sy = r.sy; trim = r.score;
        }
        // 速度：全图找回（传送）不更新速度，否则下一帧会按传送距离去预测
        if (have && !global) {
            double dt = Math.max(0.05, Math.min(3.0, (now - lastT) / 1000.0));
            vx = 0.5 * vx + 0.5 * (sx - lastX) / dt;
            vy = 0.5 * vy + 0.5 * (sy - lastY) / dt;
        } else { vx = vy = 0; }
        have = true; lastX = sx; lastY = sy; lastT = now; miss = 0;

        double c = clamp01((trim - 0.30) / 0.40);
        if (margin >= 0) c *= 0.6 + 0.4 * clamp01(margin / 0.15);
        double psr = global ? gpsr : p.psr;
        c *= 0.5 + 0.5 * clamp01((psr - 3) / 5);
        // 局部跟踪的窗口比原来小（先粗后细），对应的 psr / 领先分是在小窗口里算的，会偏低；
        // 截尾得分 ≥0.72 说明地形已经严丝合缝，别让窗口统计把可信度压到十几二十。
        if (!global && trimmed != null && trimmed.score >= 0.72) c = Math.max(c, 0.80);
        long cost = (System.nanoTime() - t0) / 1000000L;
        return new Fix(Fix.State.TRACKING, sx, sy, map.worldX(sx), map.worldY(sy), false, global,
                p.score, trim, margin, c, now, cost, null);
    }

    /** 局部搜索降采样倍数：先在 1/3 分辨率的匹配图上找候选，再在全分辨率的小窗口里精搜校验（点数与位置数都少得多，流畅很多） */
    private static final int LOCAL_CF = 3;

    private Zncc.Peak localCoarse(Template.Source src, int px, int py, int wFull) {
        final int cf = LOCAL_CF;
        Plane cb = map.coarse(cf);
        Template ct = Template.build(src, geo, map.mmScale / cf);
        if (ct == null) return null;
        int pcx = px / cf, pcy = py / cf;
        int cw = Math.max(2, (int) Math.ceil(wFull / (double) cf) + 2);
        return Zncc.searchPrior(cb, ct, pcx - cw, pcy - cw, pcx + cw, pcy + cw, 2,
                px / (double) cf, py / (double) cf, params.priorWeight);
    }

    /** 局部跟踪接不接受：完整得分、旁瓣比、去图标后得分三条都要过；通过就返回截尾精修结果（最终位置直接复用，不重复精修） */
    private Zncc.Peak localTrimOk(Zncc.Peak p, Template fine) {
        if (p == null || p.score < params.acceptLocal || p.psr < params.psrLocal) return null;
        Zncc.Peak r = Zncc.refineTrimmed(map.match(), fine, p.x, p.y, params.trimKeep, 2);
        return (r != null && r.score >= params.acceptLocalTrim) ? r : null;
    }

    private Fix fail(long now, long t0, String why) {
        miss++;
        long cost = (System.nanoTime() - t0) / 1000000L;
        if (miss >= params.lostAfter || !have) {
            have = false;
            return new Fix(Fix.State.LOST, Double.NaN, Double.NaN, Double.NaN, Double.NaN, false, false,
                    -1, -1, -1, 0, now, cost, why);
        }
        return new Fix(Fix.State.SEARCHING, lastX, lastY, map.worldX(lastX), map.worldY(lastY), true, false,
                -1, -1, -1, 0, now, cost, why);
    }

    /** 全图（或提示范围内）搜索：粗尺度前 K 个候选 → 细尺度精修 → 取最高分；margin 写进 m[0]，粗尺度峰旁瓣比写进 m[1]，截尾精修后的得分写进 m[2] */
    private Zncc.Peak globalSearch(Template.Source src, Template fine, double[] m) {
        int f = Math.max(1, params.coarse);
        Plane cb = map.coarse(f);
        Template ct = Template.build(src, geo, map.mmScale / f);
        if (ct == null || ct.sigma < params.minSigma * 0.3) return null;
        int x0 = 0, y0 = 0, x1 = cb.w, y1 = cb.h;
        if (hintR > 0) {
            x0 = (hintX - hintR) / f; x1 = (hintX + hintR) / f; y0 = (hintY - hintR) / f; y1 = (hintY + hintR) / f;
        }
        List<Zncc.Peak> cand = Zncc.topK(cb, ct, x0, y0, x1, y1, params.candidates, Math.max(3, ct.r / 2));
        if (cand.isEmpty()) return null;
        // 细尺度只在候选附近搜一次：结果留着给「次优」比较，不再把每个候选再搜一遍（真机省一半时间）
        Zncc.Peak[] qs = new Zncc.Peak[cand.size()];
        Zncc.Peak best = null;
        int bi = -1;
        for (int i = 0; i < cand.size(); i++) {
            Zncc.Peak c = cand.get(i);
            int fx = c.x * f + f / 2, fy = c.y * f + f / 2;
            Zncc.Peak q = Zncc.search(map.match(), fine, fx - f - 2, fy - f - 2, fx + f + 2, fy + f + 2, 3);
            qs[i] = q;
            if (q != null && (best == null || q.score > best.score)) { best = q; bi = i; }
        }
        if (best == null) return null;
        double sec = -1;
        for (int i = 0; i < qs.length; i++) {
            Zncc.Peak q = qs[i];
            if (q == null || i == bi) continue;
            if (Math.abs(q.x - best.x) <= fine.r / 2 && Math.abs(q.y - best.y) <= fine.r / 2) continue;
            if (q.score > sec) sec = q.score;
        }
        m[0] = sec < 0 ? 1.0 : best.score - sec;
        m[1] = cand.get(0).psr;
        Zncc.Peak tr = Zncc.refineTrimmed(map.match(), fine, best.x, best.y, params.trimKeep, 2);
        m[2] = tr == null ? -1 : tr.score;
        return best;
    }

    private static double clamp01(double v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }

    /**
     * 标定 mmScale：对一张「已知落在这张底图里」的小地图帧，在一组候选比例里找得分最高的。
     * 分两段省时间：先把底图缩小 8 倍、对所有候选比例做全图搜索选出最佳比例和大致位置，
     * 再在原尺度上围绕这个位置按更细的步长微调。只在 M0 / 换机型时用一次，不在运行时调用。
     */
    public static double calibrateScale(Frame f, MiniMapGeometry geo, Plane plane, double lo, double hi, double step) {
        Template.Source src = new Template.Source(f, MiniMapGeometry.HP_U);
        final int c = 8;
        double bestS = lo, bestScore = -2;
        int bx = -1, by = -1;
        for (double s = lo; s <= hi + 1e-9; s += step) {
            Plane cp = plane.highPass((int) Math.round(MiniMapGeometry.HP_U * s)).shrink(c);
            Template t = Template.build(src, geo, s / c);
            if (t == null || t.r * 2 + 4 >= Math.min(cp.w, cp.h)) continue;
            Zncc.Peak p = Zncc.search(cp, t, 0, 0, cp.w, cp.h, 2);
            if (p != null && p.score > bestScore) { bestScore = p.score; bestS = s; bx = p.x * c + c / 2; by = p.y * c + c / 2; }
        }
        if (bx < 0) return bestS;
        double fineBest = bestS, fineScore = -2;
        for (double s = bestS - step * 1.5; s <= bestS + step * 1.5 + 1e-9; s += step / 5) {
            Plane fp = plane.highPass((int) Math.round(MiniMapGeometry.HP_U * s));
            Template t = Template.build(src, geo, s);
            if (t == null || t.r * 2 + 4 >= Math.min(fp.w, fp.h)) continue;
            Zncc.Peak p = Zncc.search(fp, t, bx - c - 3, by - c - 3, bx + c + 3, by + c + 3, 2);
            if (p != null && p.score > fineScore) { fineScore = p.score; fineBest = s; }
        }
        return fineBest;
    }
}
