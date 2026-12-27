package com.azp.defog.mapnav;

import com.azp.defog.vision.Frame;

import java.util.ArrayList;
import java.util.List;

/**
 * 小地图定位：帧间里程计 + 小窗口校正 + 多假设累积。有状态，只在取帧线程上调用。
 *
 * 旧的 Locator 每帧单独判断「这一张够不够像」，森林、水面、飞行时单张不够像就丢；丢了只能等 3.5 秒后再赌一次单张全图匹配。
 * 新的做法：
 *   1. 里程计：相邻两帧小地图互相匹配，得到「这一步走了多少」。同一来源的画面非常像，几乎不会失败，而且不需要底图；
 *   2. 已锁定：里程计给出预测，只在预测附近几个 u 的小窗口里和底图比，像就校正，不像就先按里程计走（可信度慢慢降）；
 *   3. 没锁定：全图粗搜出十几个候选，每个候选都跟着里程计移动、在新位置上再比一次。
 *      走了几步以后，只有真正的位置还能一直像下去，假的会自己掉队——单帧分不出来的地方，几帧就分出来了；
 *   4. 锁定以后分数长期偏低，会在后台复查全图，发现明显更好的位置就换过去。
 *
 * 1.3.0026（飞行跟丢）：
 *   5. 「小地图在不在屏幕上」不再由箭头颜色一票否决：认不出箭头、但画面和上一帧接得上或和底图对得上，就照常跟踪；
 *   6. 一帧走得太远、里程计够不着时，按速度外推，在更大的窗口里直接和底图比（快速飞行奇波）；
 *   7. 开菜单 / 看剧情丢了以后记住最后位置，小地图一回来先在原处附近比一次，不用重新全图找。
 *   8. 大窗口：粗搜取前几个峰、逐个细比（真位置常排第二第三）；急转弯 / 急停偏出外推窗口时，再以「最后一次被底图证实的位置」
 *      为圆心、按隔了多久放大半径找一次；速度以底图证实过的位移为准，不留里程计认错的那一步；
 *   9. 走得慢又对得上时不做大窗口复查（走路、骑行、悬停占绝大多数，省下大半计算）；
 *  10. 对不上以后先全力找 burstMs（约 2 秒），还没找到就逐级放慢全图搜索，不跟游戏抢性能（globalGap / urgent）。
 */
public final class MapTracker implements Positioner {

    /** 阈值来自 8 段实录的离线回放，改之前先在回放里看分布 */
    public static final class Params {
        /** 里程计接受的最低相关 */
        public double odoMin = 0.55;
        /** 最大移动速度（u / 秒）。实录里飞行巡航约 11、冲刺约 20；留到约 4 倍巡航给更快的飞行奇波（弗利斯 45u = 37 米/秒） */
        public double maxSpeedU = 45;
        /** 里程计够不着时，按速度外推后在底图上找的最大半径（u） */
        public int wideWinU = 60;
        /** 连续几帧没对上时，绕着最后证实的位置找，半径最多放到多大（u） */
        public int wideMaxU = 100;
        /** 大窗口里要采信，去图标后得分至少多少（窗口越大越容易碰巧像） */
        public double wideTrim = 0.70;
        /** 里程计低于它就算没把握：小窗口的结果要和大窗口比一比，防止在错误的位置上碰巧够格 */
        public double odoSure = 0.75;
        /** 小窗口得分低于它，也要和大窗口比一比：笔直的路、岸线上里程计会顺着滑一截还得分很高，滑到的地方常有 0.75~0.88 */
        public double trimSure = 0.90;
        /** 这一帧走得比它还近（u），小窗口又对得上：滑也滑不出多远，不做大窗口复查。走路、骑行、悬停都在这一档，省下大半计算 */
        public double wideStepU = 6;
        /** 对不上以后先全力找这么久（毫秒，每帧都查大窗口、全图按 globalGapMs 查）；过了还没找到，就放慢，不跟游戏抢性能 */
        public long burstMs = 2000;
        /** 全力找过以后的最短间隔：大窗口；全图（刚放慢 / 找了 idleAfterMs 还没有，多半不在这张图上） */
        public long wideRelaxMs = 1000, globalRelaxMs = 1800, globalIdleMs = 4000, idleAfterMs = 20000;
        /** 大窗口的（去图标得分 + 原始得分）要比小窗口高出多少才换过去 */
        public double wideLead = 0.12;
        /** 认不出箭头时，里程计至少多像才算「小地图还在」 */
        public double odoPresent = 0.72;
        /** 已锁定时，去图标后的得分：≥ good 完全采信；< weak 不采信，只按里程计走 */
        public double trimGood = 0.66, trimWeak = 0.46;
        /** 单帧直接锁定：去图标后的得分、领先次优（粗搜候选之间） */
        public double instTrim = 0.80, instRaw = 0.42, instLead = 0.24;
        /** 累积锁定：至少几帧、期间至少走了多远（u）、平均得分、领先第二名 */
        public int hypFrames = 5;
        public double hypStepU = 3, hypMoveU = 12, hypEv = 0.75, hypLead = 0.75;
        /** 里程计连续撑多久（u / 毫秒）还没被底图证实，就放弃锁定 */
        public double driftMaxU = 130;
        public long driftMaxMs = 25000;
        /** 没锁定时两次全图粗搜的最短间隔；锁定但分数低时的复查间隔 */
        public long globalGapMs = 900, recheckGapMs = 5000;
        public double minSigma = 2.2;
        public double keep = 0.8;
    }

    public final Params params = new Params();

    private static final float MIX = 0.5f;
    private static final double EV0 = 0.44;
    private static final int CAND = 14, HYP_MAX = 24;

    private final BaseMap map;
    private final UMap um;
    private final MiniMapGeometry geo;

    private MiniView prev;
    private long prevT;
    private boolean have;
    private double x, y;                  // 当前位置（u）
    private double sigmaPos;              // 位置的不确定度（u）
    private double vx, vy;                // u / 秒
    private double quality;               // 最近的底图得分（滑动平均）
    private double driftU;                // 上次被底图证实以后，里程计走了多远
    private double okX, okY;              // 最后一次被底图证实的位置和时刻
    private long okT = Long.MIN_VALUE / 2;
    private volatile long lostT = Long.MIN_VALUE;      // 从什么时候开始找位置（没锁定时有意义）；MIN = 还没开始
    private long lastWideT = Long.MIN_VALUE / 2;
    private long lastOkT, lastGlobalT = Long.MIN_VALUE / 2;
    private int blind;                    // 连续多少帧里程计和底图都对不上（菜单 / 过场 / 传送）
    private double hintX, hintY, hintR = -1;

    private static final class Hyp {
        double x, y, sum, moved; int n; float last, raw;
        /** 证据：每走一段加 (得分 − EV0)，得分 = 去图标前后两个相关系数的平均；出生时的得分不算（它是从几十万个位置里挑出来的最高分，天然偏高） */
        double ev;
        double mean() { return sum / n; }
    }

    private double sinceScore;
    private List<Hyp> hyps = new ArrayList<Hyp>();

    /** 诊断：这一帧的 里程计得分 / 底图去图标后得分 / 假设数 */
    public double dbgOdo, dbgTrim; public int dbgHyps, dbgWide, dbgGlobal; public String dbgLock = "", dbgBest = "", dbgInst = "";

    public MapTracker(BaseMap map, UMap um, MiniMapGeometry geo) {
        this.map = map; this.um = um; this.geo = geo;
    }

    public UMap umap() { return um; }

    /** 见过几次箭头。见过 3 次以后才用它拦帧：HUD 位置不同的机型上认不出箭头时，不至于整个定位停摆 */
    private int arrowSeen;
    private boolean offScreen;
    /** 丢锁前的最后位置：菜单关掉后多半还在原地，先在这附近比一次 */
    private boolean parked;
    private double parkX, parkY;

    /** 这一帧小地图是不是被菜单 / 大地图 / 加载画面盖住了 */
    public boolean offScreen() { return offScreen; }

    public void reset() {
        have = false; prev = null; parked = false; hyps.clear(); lastGlobalT = Long.MIN_VALUE / 2; blind = 0; vx = vy = 0; hintR = -1; lostT = Long.MIN_VALUE;
    }

    /** 直接给一个位置（大地图校准，底图像素）：下一帧起在附近校正 */
    public void seed(double bx, double by, long now) {
        x = um.toU(bx); y = um.toU(by); have = true; sigmaPos = 8; quality = 0.6; driftU = 0; lastOkT = now; blind = 0;
        hyps.clear(); vx = vy = 0; parked = false;
    }

    /** 提示大概位置（底图像素），全图搜索只搜这个范围；r <= 0 取消 */
    public void setHint(double bx, double by, double r) {
        hintX = um.toU(bx); hintY = um.toU(by); hintR = r <= 0 ? -1 : um.toU(r);
    }

    public boolean locked() { return have; }

    // ------------------------------------------------------------------ 每帧

    @Override public Fix update(Frame f, long now) {
        final long t0 = System.nanoTime();
        if (lostT == Long.MIN_VALUE) lostT = now;
        dbgOdo = dbgTrim = Double.NaN; dbgHyps = hyps.size();
        offScreen = false;
        final boolean arrow = MiniPresence.present(f, geo);
        if (arrow && arrowSeen < 3) arrowSeen++;
        MiniView view = MiniView.from(f, geo);
        if (!arrow && arrowSeen >= 3 && !(view != null && view.sigma >= params.minSigma && looksLikeMap(view, now))) {
            offScreen = true; prev = null; vx = vy = 0;
            return miss(now, t0, "小地图不在屏幕上（菜单 / 大地图 / 传送中）");
        }
        if (view == null) return miss(now, t0, "取帧没盖住小地图");
        if (view.sigma < params.minSigma) { prev = null; return miss(now, t0, "小地图几乎是纯色（菜单 / 过场 / 水面中央）"); }

        // ---- 里程计
        double ox = 0, oy = 0;
        boolean odo = false;
        final double v0x = vx, v0y = vy, x0 = x, y0 = y, sigma0 = sigmaPos;      // 这一帧之前的速度和位置：里程计认错时靠它外推
        final double dt = prev == null ? 0 : (now - prevT) / 1000.0;
        if (prev != null && dt > 0 && dt <= 5) {
            Mat8.Hit h = odometry(prev, view, dt);
            dbgOdo = h == null ? -1 : h.score;
            if (h != null && h.score >= params.odoMin) {
                ox = h.sx - MiniView.R; oy = h.sy - MiniView.R; odo = true;
                double k = Math.min(1, dt / 0.6);
                vx += k * (ox / dt - vx); vy += k * (oy / dt - vy);
            }
        }
        prev = view; prevT = now;
        final double step = Math.hypot(ox, oy);

        final Mat8.Tpl tc = Mat8.tpl(view.v, view.mask, MiniView.SIDE, UMap.COARSE, MiniView.MATCH_R, 1);
        final Mat8.Tpl tf = Mat8.tpl(view.v, view.mask, MiniView.SIDE, 1, MiniView.MATCH_R, 2);

        for (Hyp h : hyps) { h.x += ox; h.y += oy; h.moved += step; }

        String why = null;
        if (!have && parked) {
            parked = false;
            Hyp m = measure(tc, tf, parkX, parkY, 34);
            if (m != null && m.last >= params.wideTrim && m.raw >= 0.30) {
                x = m.x; y = m.y; have = true; sigmaPos = 2; quality = m.last; driftU = 0; lastOkT = now; blind = 0; hyps.clear();
                dbgLock = String.format("回到原处 %.2f/%.2f", m.last, m.raw);
            }
        }
        if (have) {
            // 里程计没接上（一帧走得太远 / 画面断了一下）：先按最近的速度往前推，再到底图上找
            // （只推一次：连续对不上还一直往前推，会越跑越远，反而找不回来）
            if (!odo && dt > 0 && dt <= 5 && blind == 0) { x += vx * dt; y += vy * dt; }
            if (odo) { x += ox; y += oy; sigmaPos = Math.min(40, sigmaPos + 0.25 + 0.03 * step); driftU += step; }
            else sigmaPos = Math.min(40, sigmaPos + Math.max(2, 26 * Math.min(1.5, Math.max(dt, 0.1))));
            Hyp m = measure(tc, tf, x, y, (int) Math.ceil(Math.min(34, 2.5 + 2 * sigmaPos)));
            boolean wide = false;
            // 窗口越大越容易碰巧像，门槛跟着提高
            double need = params.trimWeak + 0.006 * Math.min(30, sigmaPos);
            final boolean bad = !odo || m == null || m.last < need;
            final boolean doubt = !bad && Math.max(step, Math.hypot(v0x, v0y) * dt) > params.wideStepU && (dbgOdo < params.odoSure || m.last < params.trimSure);
            if (dt > 0 && (doubt || (bad && (now - lastOkT <= params.burstMs || now - lastWideT >= params.wideRelaxMs)))) {
                lastWideT = now; dbgWide++;
                // 里程计没把握（一帧走得太远、单调地形、直路上顺着滑），或者小窗口不够像：以「上一帧的位置 + 上一帧的速度」为中心
                // 放大窗口再找一次（不用这一帧里程计给的速度，它可能正是错的）。要求够像、并且明显比小窗口里那个好，才采信
                Hyp q = wideSearch(tc, tf, x0 + v0x * dt, y0 + v0y * dt, params.wideWinU);
                // 急转弯 / 急停会偏出外推的窗口：再以最后证实的位置为圆心找一次，半径按隔了多久放大
                double el = (now - okT) / 1000.0;
                if (el > 0 && el <= 12 && (q == null || q.last < params.trimSure)) {
                    Hyp q2 = wideSearch(tc, tf, okX, okY, (int) Math.min(params.wideMaxU, 10 + 1.3 * params.maxSpeedU * el));
                    if (q2 != null && (q == null || q2.last + q2.raw > q.last + q.raw)) q = q2;
                }
                if (q != null && q.last >= params.wideTrim && q.raw >= 0.30
                        && (m == null || m.last < need || q.last + q.raw > m.last + m.raw + params.wideLead)) {
                    m = q; sigmaPos = Math.max(sigmaPos, 8); need = params.trimWeak; wide = true;
                }
            }
            dbgTrim = m == null ? -1 : m.last;
            if (m != null && m.last >= need) {
                double w = clamp((m.last - params.trimWeak) / (params.trimGood - params.trimWeak), 0.15, 1);
                if (!odo || wide) w = 1;
                x += (m.x - x) * w; y += (m.y - y) * w;
                // 速度以底图证实过的位移为准，不留里程计的错
                if (dt > 0 && dt <= 5 && sigma0 < 4 && w > 0.6) {
                    double k = Math.min(1, dt / 0.6), dx = (x - x0) / dt, dy = (y - y0) / dt;
                    if (Math.hypot(dx, dy) <= 1.6 * params.maxSpeedU) { vx = v0x + k * (dx - v0x); vy = v0y + k * (dy - v0y); }
                }
                sigmaPos = Math.max(0.6, sigmaPos * (1 - 0.8 * w));
                quality = 0.75 * quality + 0.25 * m.last;
                if (m.last >= need + 0.05 || w > 0.4) { lastOkT = now; driftU = 0; okX = x; okY = y; okT = now; }
                blind = 0;
            } else {
                quality = 0.85 * quality + 0.15 * Math.max(0.2, m == null ? 0 : m.last);
                if (!odo) blind++; else blind = 0;
                why = odo ? "推算：按小地图位移走，等底图对上" : "画面切换，等小地图回来";
            }
            if (blind >= 6 || driftU > params.driftMaxU || now - lastOkT > params.driftMaxMs) {
                giveUp(now);
            }
        }

        boolean jumped = false;
        if (!have || (quality < 0.55 && sigmaPos > 1)) {
            if (!have && dbgOdo < params.odoMin && !odo && dt > 0) decayHyps();
            // 只在真的走开了一段之后才再计一次分：站着不动、同一个画面看一百遍也不是新证据
            sinceScore += step;
            if (sinceScore >= params.hypStepU) { sinceScore = 0; scoreHyps(tc, tf); }
            boolean searched = false;
            double lead = -1;
            if (now - lastGlobalT >= (have ? params.recheckGapMs : globalGap(now))) {
                lastGlobalT = now; searched = true; dbgGlobal++;
                lead = globalCandidates(view, tc, tf);
            }
            Hyp b = pick(searched, lead);
            if (b != null && (!have || (Math.hypot(b.x - x, b.y - y) > 12 && b.mean() > quality + 0.10))) {
                x = b.x; y = b.y; have = true; jumped = true; sigmaPos = 1; quality = b.last; driftU = 0; lastOkT = now; blind = 0;
                hyps.clear(); why = null;
            } else if (!have) why = "正在比对 " + hyps.size() + " 个候选位置（走几步会更快锁定）";
        } else if (!hyps.isEmpty()) hyps.clear();
        dbgHyps = hyps.size();

        if (!have) return miss(now, t0, why);
        final double bx = um.toBase(x), by = um.toBase(y);
        double c = clamp((quality - 0.40) / 0.32, 0, 1) * clamp(1.15 - sigmaPos / 25, 0.2, 1) * clamp(1 - driftU / (1.4 * params.driftMaxU), 0.3, 1);
        boolean dr = why != null;
        long cost = (System.nanoTime() - t0) / 1000000L;
        if (dr && !odo) return new Fix(Fix.State.SEARCHING, bx, by, map.worldX(bx), map.worldY(by), true, false, -1, dbgTrim, -1, c, now, cost, why);
        return new Fix(Fix.State.TRACKING, bx, by, map.worldX(bx), map.worldY(by), false, jumped, dbgOdo, dbgTrim, -1,
                Math.max(0.05, c), now, cost, dr ? why : null);
    }

    /** 放弃锁定，但上次的位置留作一个候选，并记成「原处」（开菜单、看剧情回来多半还在原地） */
    private void giveUp(long now) {
        Hyp h = new Hyp(); h.x = x; h.y = y; h.n = 1; h.sum = 0.5; hyps.clear(); hyps.add(h);
        have = false; lastGlobalT = Long.MIN_VALUE / 2;
        parked = true; parkX = x; parkY = y; lostT = now;
    }

    /**
     * 认不出箭头时的复核：和上一帧小地图接得上，或者就在预测位置附近和底图对得上，说明小地图还在，
     * 只是箭头被地形颜色 / 图标 / 特效干扰了。菜单和大地图的画面两样都做不到。
     */
    private boolean looksLikeMap(MiniView v, long now) {
        if (!have) return false;
        final double dt = prev == null ? 0 : (now - prevT) / 1000.0;
        if (prev != null && dt > 0 && dt <= 5) {
            Mat8.Hit h = odometry(prev, v, dt);
            if (h != null && h.score >= params.odoPresent) return true;
        }
        Mat8.Tpl tc = Mat8.tpl(v.v, v.mask, MiniView.SIDE, UMap.COARSE, MiniView.MATCH_R, 1);
        Mat8.Tpl tf = Mat8.tpl(v.v, v.mask, MiniView.SIDE, 1, MiniView.MATCH_R, 2);
        Hyp m = measure(tc, tf, x + vx * Math.min(dt, 5), y + vy * Math.min(dt, 5), 34);
        return m != null && m.last >= params.wideTrim && m.raw >= 0.30;
    }

    /** 没锁定时隔多久扫一次全图：刚丢的一两秒全力找，之后逐级放慢。候选位置照样每帧跟着走、跟着比，放慢的只是「再捞一批新候选」 */
    private long globalGap(long now) {
        long lost = now - lostT;
        return lost <= params.burstMs ? params.globalGapMs : lost <= params.idleAfterMs ? params.globalRelaxMs : params.globalIdleMs;
    }

    /** 刚丢（或刚开始找）的那一两秒：值得多花点性能换回准确位置。取帧节奏也看它 */
    public boolean urgent(long now) {
        return have ? blind > 0 && now - lastOkT <= params.burstMs : lostT != Long.MIN_VALUE && !offScreen && now - lostT <= params.burstMs;
    }

    private Fix miss(long now, long t0, String why) {
        long cost = (System.nanoTime() - t0) / 1000000L;
        if (have) {
            if (++blind >= 6) {
                giveUp(now);
            } else {
                double bx = um.toBase(x), by = um.toBase(y);
                return new Fix(Fix.State.SEARCHING, bx, by, map.worldX(bx), map.worldY(by), true, false, -1, -1, -1, 0, now, cost, why);
            }
        }
        return new Fix(Fix.State.LOST, Double.NaN, Double.NaN, Double.NaN, Double.NaN, false, false, -1, -1, -1, 0, now, cost, why);
    }

    // ------------------------------------------------------------------ 里程计

    /** 用当前帧中间 40u 的圆盘去上一帧里找：找到的圆心 = 当前位置在上一帧里的坐标 */
    private Mat8.Hit odometry(MiniView a, MiniView b, double dt) {
        final int S = MiniView.SIDE;
        final Mat8 ma = new Mat8(S, S, a.v);
        double reachU = Math.min(30, 4 + params.maxSpeedU * dt);
        final int rad = (int) Math.max(24, MiniView.MATCH_R - reachU - 2);
        // 先 1/3 分辨率全窗口，再原分辨率 ±2
        final int c = 3;
        Mat8 ac = UMap.shrink(ma, c);
        Mat8.Tpl tc = Mat8.tpl(b.v, b.mask, S, c, rad, 1);
        int cc = (int) Math.round((MiniView.R + 0.5) / c), w = (int) Math.ceil(reachU / c);
        double px = MiniView.R + clamp(vx * dt, -reachU, reachU), py = MiniView.R + clamp(vy * dt, -reachU, reachU);
        Mat8.Hit h = ac.search(tc, cc - w, cc - w, cc + w, cc + w, px / c, py / c, 0.03, 2);
        if (h == null) return null;
        int fx = (int) Math.round(h.sx * c), fy = (int) Math.round(h.sy * c);
        Mat8.Tpl tf = Mat8.tpl(b.v, b.mask, S, 1, rad, 2);
        return ma.search(tf, fx - 3, fy - 3, fx + 3, fy + 3, fx, fy, 0, 2);
    }

    // ------------------------------------------------------------------ 和底图比

    /** 在 (cx, cy) ± win 里找最像的位置；小窗口直接细搜，大窗口先粗后细 */
    private Hyp measure(Mat8.Tpl tc, Mat8.Tpl tf, double cx, double cy, int win) {
        double sx = cx, sy = cy;
        int fine = win;
        if (win > 5) {
            int f = UMap.COARSE, w = (win + f - 1) / f;
            int ccx = (int) Math.round((cx + 0.5) / f), ccy = (int) Math.round((cy + 0.5) / f);
            Mat8.Hit h = um.coarse.search(tc, ccx - w, ccy - w, ccx + w, ccy + w, (cx + 0.5) / f, (cy + 0.5) / f, 0.04, 1);
            if (h == null) return null;
            sx = h.sx * f; sy = h.sy * f; fine = 3;
        }
        int ix = (int) Math.round(sx), iy = (int) Math.round(sy);
        Mat8.Hit h = um.fine.search(tf, ix - fine, iy - fine, ix + fine, iy + fine, cx, cy, 0.03, 2);
        if (h == null) return null;
        Hyp r = new Hyp();
        r.x = h.sx; r.y = h.sy; r.n = 1; r.last = um.fine.trimmed(tf, h.x, h.y, params.keep); r.sum = r.last; r.raw = h.score;
        return r;
    }

    /** 大窗口：粗搜取前几个峰，逐个细比，挑最像的。只看最高的那个峰会漏：粗图上路和岸线到处都有点像，真位置常常排第二第三 */
    private Hyp wideSearch(Mat8.Tpl tc, Mat8.Tpl tf, double cx, double cy, int win) {
        final int f = UMap.COARSE, w = (win + f - 1) / f, K = 6;
        final int ccx = (int) Math.round((cx + 0.5) / f), ccy = (int) Math.round((cy + 0.5) / f);
        final int[] kx = new int[K], ky = new int[K];
        final float[] ks = new float[K];
        int n = 0;
        for (int yy = ccy - w; yy <= ccy + w; yy++) for (int xx = ccx - w; xx <= ccx + w; xx++) {
            float s = um.coarse.score(tc, xx, yy);
            if (s < 0.15f || (n == K && s <= ks[K - 1])) continue;
            int near = -1;
            for (int i = 0; i < n; i++) if (Math.abs(kx[i] - xx) <= 2 && Math.abs(ky[i] - yy) <= 2) { near = i; break; }
            int p;
            if (near >= 0) { if (ks[near] >= s) continue; p = near; }
            else p = n < K ? n++ : K - 1;
            while (p > 0 && ks[p - 1] < s) { ks[p] = ks[p - 1]; kx[p] = kx[p - 1]; ky[p] = ky[p - 1]; p--; }
            ks[p] = s; kx[p] = xx; ky[p] = yy;
        }
        Hyp best = null;
        for (int i = 0; i < n; i++) {
            Hyp m = measure(tc, tf, kx[i] * f, ky[i] * f, 3);
            if (m != null && (best == null || m.last + m.raw > best.last + best.raw)) best = m;
        }
        return best;
    }

    // ------------------------------------------------------------------ 多假设

    private void decayHyps() { for (Hyp h : hyps) { h.sum = 0.5 * h.sum; h.n = Math.max(1, h.n / 2); h.sum = Math.min(h.sum, h.n * 0.6); h.ev *= 0.5; } }

    private void scoreHyps(Mat8.Tpl tc, Mat8.Tpl tf) {
        List<Hyp> keep = new ArrayList<Hyp>();
        for (Hyp h : hyps) {
            Hyp m = measure(tc, tf, h.x, h.y, 5);
            float s = m == null ? 0 : MIX * m.last + (1 - MIX) * m.raw;
            if (m != null && m.last > 0.4) { h.x += 0.6 * (m.x - h.x); h.y += 0.6 * (m.y - h.y); }
            h.sum += s; h.n++; h.last = m == null ? 0 : m.last; h.raw = m == null ? 0 : m.raw; h.ev = Math.max(-0.3, h.ev + s - EV0);
            if (h.n >= 3 && h.ev < -0.15) continue;
            addMerged(keep, h);
        }
        hyps = keep;
    }

    private static void addMerged(List<Hyp> l, Hyp h) {
        for (int i = 0; i < l.size(); i++) {
            Hyp o = l.get(i);
            if (Math.abs(o.x - h.x) < 6 && Math.abs(o.y - h.y) < 6) {
                if (h.ev > o.ev) l.set(i, h);
                return;
            }
        }
        l.add(h);
    }

    /** 全图粗搜 → 细比 → 并进假设表。返回最佳候选领先次优多少 */
    private double globalCandidates(MiniView view, Mat8.Tpl tc, Mat8.Tpl tf) {
        final Mat8 cb = um.coarse;
        final byte[] reach = um.reach();
        final int f = UMap.COARSE;
        Mat8.Tpl sparse = Mat8.tpl(view.v, view.mask, MiniView.SIDE, f, MiniView.MATCH_R, 2);
        int x0 = tc.r, y0 = tc.r, x1 = cb.w - tc.r - 1, y1 = cb.h - tc.r - 1;
        if (hintR > 0) {
            x0 = Math.max(x0, (int) ((hintX - hintR) / f)); x1 = Math.min(x1, (int) ((hintX + hintR) / f));
            y0 = Math.max(y0, (int) ((hintY - hintR) / f)); y1 = Math.min(y1, (int) ((hintY + hintR) / f));
        }
        if (x1 < x0 || y1 < y0) return -1;
        // 先隔点扫一半的位置，前 40 名再在邻域里用完整模板比
        final int K = 40;
        int[] kx = new int[K], ky = new int[K]; float[] ks = new float[K]; int kn = 0;
        for (int yy = y0; yy <= y1; yy++) for (int xx = x0 + ((yy - y0) & 1); xx <= x1; xx += 2) {
            if (reach != null && reach[yy * cb.w + xx] == 0) continue;
            float s = cb.score(sparse, xx, yy);
            if (kn == K && s <= ks[K - 1]) continue;
            int near = -1;
            for (int i = 0; i < kn; i++) if (Math.abs(kx[i] - xx) <= 3 && Math.abs(ky[i] - yy) <= 3) { near = i; break; }
            int p;
            if (near >= 0) { if (ks[near] >= s) continue; p = near; }
            else p = kn < K ? kn++ : K - 1;
            while (p > 0 && ks[p - 1] < s) { ks[p] = ks[p - 1]; kx[p] = kx[p - 1]; ky[p] = ky[p - 1]; p--; }
            ks[p] = s; kx[p] = xx; ky[p] = yy;
        }
        List<Hyp> fresh = new ArrayList<Hyp>();
        for (int i = 0; i < kn; i++) {
            Mat8.Hit h = cb.search(tc, kx[i] - 1, ky[i] - 1, kx[i] + 1, ky[i] + 1, kx[i], ky[i], 0, 1);
            if (h == null) continue;
            Hyp m = new Hyp(); m.x = h.sx * f; m.y = h.sy * f; m.last = h.score;
            fresh.add(m);
        }
        java.util.Collections.sort(fresh, new java.util.Comparator<Hyp>() {
            @Override public int compare(Hyp a, Hyp b) { return Float.compare(b.last, a.last); }
        });
        List<Hyp> best = new ArrayList<Hyp>();
        for (int i = 0; i < fresh.size() && i < CAND; i++) {
            Hyp m = measure(tc, tf, fresh.get(i).x, fresh.get(i).y, 3);
            if (m != null) addMerged(best, m);
        }
        java.util.Collections.sort(best, new java.util.Comparator<Hyp>() {
            @Override public int compare(Hyp a, Hyp b) { return Float.compare(b.raw, a.raw); }
        });
        for (Hyp m : best) {
            boolean dup = false;
            for (Hyp h : hyps) if (Math.abs(h.x - m.x) < 6 && Math.abs(h.y - m.y) < 6) { dup = true; if (h.n == 1) { h.sum = Math.max(h.sum, m.last); } h.last = m.last; h.raw = m.raw; break; }
            if (!dup) hyps.add(m);
        }
        while (hyps.size() > HYP_MAX) {
            int wi = 0;
            for (int i = 1; i < hyps.size(); i++) if (rank(hyps.get(i)) < rank(hyps.get(wi))) wi = i;
            hyps.remove(wi);
        }
        if (best.size() > 1) dbgInst = String.format("I trim%.2f raw%.2f lead%.2f rlead%.2f (%.0f,%.0f)", best.get(0).last, best.get(0).raw, best.get(0).last - best.get(1).last, best.get(0).raw - best.get(1).raw, um.toBase(best.get(0).x), um.toBase(best.get(0).y));
        return best.isEmpty() ? -1 : best.size() < 2 ? 1 : best.get(0).raw - best.get(1).raw;
    }

    /** 有没有哪个假设可以锁定了 */
    private Hyp pick(boolean searched, double lead) {
        Hyp a = null;
        for (Hyp h : hyps) if (a == null || h.raw > a.raw) a = h;
        if (searched && a != null && a.last >= params.instTrim && a.raw >= params.instRaw && lead >= params.instLead) { dbgLock = String.format("单帧 %.2f/%.2f 领先 %.2f", a.last, a.raw, lead); return a; }
        // 累积：证据够多，而且比第二名多出一截。假的位置偶尔像一两步，但不会一直像
        Hyp b = null; double second = 0;
        for (Hyp h : hyps) if (b == null || h.ev > b.ev) b = h;
        if (b == null) return null;
        for (Hyp h : hyps) if (h != b) second = Math.max(second, h.ev);
        dbgBest = String.format("ev %.2f/%.2f n%d 走%.0f (%.0f,%.0f)", b.ev, second, b.n, b.moved, um.toBase(b.x), um.toBase(b.y));
        if (b.n < params.hypFrames || b.moved < params.hypMoveU || b.ev < params.hypEv || b.ev - second < params.hypLead) return null;
        dbgLock = "累积 " + dbgBest;
        return b;
    }

    private static double rank(Hyp h) { return h.ev + 0.3 * (h.last - EV0); }

    private static double clamp(double v, double lo, double hi) { return v < lo ? lo : v > hi ? hi : v; }
}
