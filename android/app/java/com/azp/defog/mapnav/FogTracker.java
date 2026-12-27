package com.azp.defog.mapnav;

/**
 * 把定位结果（Fix）变成迷雾：一段连续的路径上，真实覆盖（SEEN）跟着角色走，显示的雾（SHOWN）沿路径滞后。
 *
 * 为什么用「沿路径滞后」：用户要的是角色不在擦除圆的圆心——圆被 5 条平行线切开、圆心在第 3 条、角色在最上面第 1 条线的中点，
 * 也就是角色在圆里靠前的位置（离圆心 2/3 半径），这样走路时角色前方还留着雾，一眼看出哪里没去过。
 * 如果只是「圆心 = 角色位置 − 朝向 × 偏移」，拐弯时圆心会脱离走过的路，擦出游戏其实没扫到的区域。
 * 改成「圆心 = 沿已走路径往回数 偏移 的那个点」：显示圆永远是以路径上某个真实走过的点为圆心的 100 米圆，
 * 所以 SHOWN 一定是 SEEN 的子集；直线行走时角色刚好落在圆里「前方 2/3 半径」处，和用户描述的几何一致；
 * 不需要估计朝向，站着不动、噪声抖动也不会让圆乱转。
 *
 * 「一段连续路径」的边界（遇到就断开，不在两头之间连线、也不补擦）：
 *   · 定位丢了（LOST / SEARCHING / 置信太低）超过 gapMs；
 *   · 位置跳变超过合理速度（传送、全图找回到另一个地方）；
 *   · 换日 / 换地图（调用方 breakSegment）。
 * 断开前把滞后的那一截补擦完（那段路确实走过），所以显示的雾在断点处「追上」角色。
 * 站着不动超过 catchUpMs 也追上一次（角色站定后四周 100 米游戏其实都看到了）。
 *
 * 单位全部是世界单位（FogMap 的坐标），时间用单调毫秒。只在一个线程上调用。
 */
public final class FogTracker {

    public static final class Params {
        /** 游戏里检测特殊体的半径（米）。「100 米」来自用户；是否严格等于 100 个游戏单位待核对（见 MapCal） */
        public double radiusM = 100;
        /** 角色离圆心的距离占半径的比例：2/3 = 圆被 5 条平行线切成 6 条，角色在最上面（第 1 条）线的中点。0 = 圆心就是角色 */
        public double anchorFrac = 2.0 / 3.0;
        /** 低于它的定位不进覆盖 */
        public double minConf = 0.30;
        /** 超过这么久没有可用定位就断开这一段 */
        public long gapMs = 4000;
        /** 判传送用的最大合理速度（米/秒）。实录最快：骑行 8.8、飞行约 9~11；留到 40 给更快的飞行奇波 */
        public double maxSpeedMps = 40;
        /** 判传送的余量（米），盖住定位抖动 */
        public double jumpSlackM = 40;
        /** 比这更小的位移当成抖动，不记入路径（米） */
        public double minStepM = 1.0;
        /** 圆心每挪这么多半径擦一次，保证擦出的是连续的带子 */
        public double stepFrac = 0.2;
        /** 站着不动多久后让显示的雾追上角色（毫秒）；<=0 关闭 */
        public long catchUpMs = 8000;
        /** 动了多少米以内算「没动」（米） */
        public double catchUpMoveM = 4;
    }

    public final Params params = new Params();

    private final FogMap fog;
    private final MapCal cal;

    // 当前这一段路径（世界单位）
    private boolean active;
    private double[] px = new double[256], py = new double[256], cum = new double[256];
    private int len;
    private double seenDone, lagDone;
    private long lastGoodT;
    private double moveRefX, moveRefY;
    private long moveRefT;
    private boolean caughtUp;
    private double lagX = Double.NaN, lagY = Double.NaN;
    private int segments;

    public FogTracker(MapCal cal, FogMap fog) {
        this.cal = cal; this.fog = fog;
    }

    public boolean active() { return active; }

    public int segments() { return segments; }

    /** 当前显示圆的圆心（世界单位）；没有路径时 NaN */
    public double lagX() { return lagX; }

    public double lagY() { return lagY; }

    private double R() { return cal.metersToUnits(params.radiusM); }

    /** 每来一个定位结果调一次（不管成败：失败的结果用来计时断开）。tMs 是单调毫秒 */
    public void onFix(Fix f, long tMs) {
        boolean usable = f != null && f.state == Fix.State.TRACKING && !f.stale && f.hasPosition() && f.conf >= params.minConf;
        if (!usable) {
            if (active && tMs - lastGoodT > params.gapMs) breakSegment();
            return;
        }
        double x = f.worldX, y = f.worldY;
        if (active) {
            long dt = tMs - lastGoodT;
            double d = Math.hypot(x - px[len - 1], y - py[len - 1]);
            double allowed = cal.metersToUnits(params.maxSpeedMps) * Math.max(dt / 1000.0, 1.0) + cal.metersToUnits(params.jumpSlackM);
            if (dt > params.gapMs || d > allowed) breakSegment();
        }
        if (!active) {
            start(x, y, tMs);
            return;
        }
        double minStep = cal.metersToUnits(params.minStepM);
        double d = Math.hypot(x - px[len - 1], y - py[len - 1]);
        lastGoodT = tMs;
        if (d >= minStep) {
            append(x, y, cum[len - 1] + d);
            advance();
        }
        // 站定检测
        double mv = cal.metersToUnits(params.catchUpMoveM);
        if (Math.hypot(x - moveRefX, y - moveRefY) >= mv) {
            moveRefX = x; moveRefY = y; moveRefT = tMs; caughtUp = false;
        } else if (params.catchUpMs > 0 && !caughtUp && tMs - moveRefT >= params.catchUpMs) {
            flush();
            caughtUp = true;
        }
    }

    /** 断开当前这一段：先把滞后的显示补擦到角色位置 */
    public void breakSegment() {
        if (active) { flush(); active = false; }
    }

    /** 让显示的雾追上角色（沿路径补擦，圆心都落在走过的点上，不会多擦） */
    public void flush() {
        if (!active) return;
        eraseShownTo(cum[len - 1]);
    }

    // ---- 内部 ----

    private void start(double x, double y, long tMs) {
        active = true; segments++;
        len = 0;
        append(x, y, 0);
        seenDone = 0; lagDone = 0;
        lastGoodT = tMs; moveRefX = x; moveRefY = y; moveRefT = tMs; caughtUp = false;
        fog.eraseDisc(FogMap.Layer.SEEN, x, y, R());
        fog.eraseDisc(FogMap.Layer.SHOWN, x, y, R());
        lagX = x; lagY = y;
    }

    private void append(double x, double y, double c) {
        if (len == px.length) {
            int m = len * 2;
            px = java.util.Arrays.copyOf(px, m); py = java.util.Arrays.copyOf(py, m); cum = java.util.Arrays.copyOf(cum, m);
        }
        px[len] = x; py[len] = y; cum[len] = c; len++;
    }

    private void advance() {
        double sNow = cum[len - 1];
        double step = Math.max(1e-6, params.stepFrac * R());
        for (double a = seenDone + step; a < sNow; a += step) {
            double[] p = at(a);
            fog.eraseDisc(FogMap.Layer.SEEN, p[0], p[1], R());
        }
        double[] e = at(sNow);
        fog.eraseDisc(FogMap.Layer.SEEN, e[0], e[1], R());
        seenDone = sNow;
        eraseShownTo(Math.max(0, sNow - params.anchorFrac * R()));
        prune();
    }

    private void eraseShownTo(double target) {
        if (target <= lagDone) {
            double[] c = at(lagDone);
            lagX = c[0]; lagY = c[1];
            return;
        }
        double step = Math.max(1e-6, params.stepFrac * R());
        for (double a = lagDone + step; a < target; a += step) {
            double[] p = at(a);
            fog.eraseDisc(FogMap.Layer.SHOWN, p[0], p[1], R());
        }
        double[] e = at(target);
        fog.eraseDisc(FogMap.Layer.SHOWN, e[0], e[1], R());
        lagDone = target;
        lagX = e[0]; lagY = e[1];
    }

    /** 路径上弧长 a 处的点（a 超出范围就取端点） */
    private double[] at(double a) {
        if (a <= cum[0]) return new double[]{px[0], py[0]};
        if (a >= cum[len - 1]) return new double[]{px[len - 1], py[len - 1]};
        int lo = 0, hi = len - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (cum[mid] <= a) lo = mid; else hi = mid;
        }
        double t = (a - cum[lo]) / Math.max(1e-9, cum[hi] - cum[lo]);
        return new double[]{px[lo] + (px[hi] - px[lo]) * t, py[lo] + (py[hi] - py[lo]) * t};
    }

    /** 丢掉已经不会再用到的老点（滞后圆心之前的） */
    private void prune() {
        if (len < 2048) return;
        int i0 = 0;
        while (i0 + 1 < len && cum[i0 + 1] <= lagDone) i0++;
        if (i0 < len / 2) return;
        int m = len - i0;
        System.arraycopy(px, i0, px, 0, m);
        System.arraycopy(py, i0, py, 0, m);
        System.arraycopy(cum, i0, cum, 0, m);
        len = m;
    }
}
