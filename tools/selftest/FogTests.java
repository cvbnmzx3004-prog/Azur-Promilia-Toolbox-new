import com.azp.defog.mapnav.Fix;
import com.azp.defog.mapnav.FogFiles;
import com.azp.defog.mapnav.FogMap;
import com.azp.defog.mapnav.FogRender;
import com.azp.defog.mapnav.FogTracker;
import com.azp.defog.mapnav.MapCal;

import java.io.File;

/**
 * 迷雾层的自检（纯 Java）：世界单位 ↔ 米的换算、迷雾位图、「真实覆盖 + 沿路径滞后的显示」、断开规则、渲染、落盘。
 * 换算常数用星图数据里的真实点核对（点的 game 坐标和 map 坐标）。
 */
public class FogTests {

    static void check(boolean ok, String what) { SelfTest.check(ok, what); }
    static void section(String s) { SelfTest.section(s); }

    static final MapCal X = MapCal.XINAYA, F = MapCal.FULISI;

    static boolean near(double a, double b, double tol) { return Math.abs(a - b) <= tol; }

    /** 沿 x 方向（向东）走 meters 米，每秒一次定位，速度 mps；返回结束时的 t */
    static long walkEast(FogTracker t, double x0, double y, double mps, double meters, long t0, double mpu) {
        long tt = t0;
        double x = x0, end = x0 + meters * mpu;
        while (x < end) {
            x = Math.min(end, x + mps * mpu);
            tt += 1000;
            t.onFix(Fix.at(x, y, 0.9, tt), tt);
        }
        return tt;
    }

    public static void run() {
        calTests();
        mapTests();
        trackerTests();
        renderAndFileTests();
    }

    // ---------------------------------------------------------------- 换算
    static void calTests() {
        section("迷雾：世界单位 ↔ 游戏坐标（米）");
        check(near(X.unitsPerMeter, 7.8019, 0.0005) && near(F.unitsPerMeter, 6.5536, 1e-9), "每米多少世界单位：新芽山谷 7.8019、弗利斯 6.5536");
        check(near(X.metersToUnits(100), 780.19, 0.01) && near(F.metersToUnits(100), 655.36, 0.001), "100 米：新芽山谷 780.19、弗利斯 655.36 世界单位");
        // 星图数据里的真实点：game(x,z) ↔ map(lng,lat)；世界 y = -lat
        double[] p = F.fromGame(330.99, 1334.45);
        check(near(p[0], -1762.984, 0.01) && near(p[1], -4813.292, 0.01), "弗利斯真实点：游戏坐标 → 世界坐标（误差 0.01 以内）");
        double[][] xs = {{-230.173, 577.849, -1881.609, 4851.607}, {516.32, 251.4, 3942.459, 2304.683}, {-103.5068, 725.2413, -893.371, 6001.547}};
        boolean all = true;
        for (double[] r : xs) {
            double[] q = X.fromGame(r[0], r[1]);
            all &= near(q[0], r[2], 0.01) && near(q[1], -r[3], 0.01);
        }
        check(all, "新芽山谷 3 个真实点：游戏坐标 → 世界坐标（误差 0.01 以内）");
        double[] c = X.fromGame(X.offX, X.offZ);
        check(near(c[0], 0, 1e-9) && near(c[1], 0, 1e-9), "mapOffset 对应世界坐标原点（大地图正中）");
        double[] back = F.toGame(-1762.984, -4813.292);
        check(near(back[0], 330.99, 0.01) && near(back[1], 1334.45, 0.01), "游戏坐标 ↔ 世界坐标来回换算一致");
        check(MapCal.forId("xinaya") == X && MapCal.forId("fulisi") == F && MapCal.forId("shalulu") == MapCal.SHALULU && MapCal.forId("nowhere") == null,
                "按 id 取地图（含夏露露村）；没有的返回 null");

        // 夏露露村：旋转 180°，世界 x、y 都和游戏 x、z 反向。点取自星图 shalulu-worldmap.json（世界 x = 8·lng − 8192，y = 8192 − 8·lat）
        MapCal V = MapCal.SHALULU;
        check(near(V.unitsPerMeter, 46.8114, 0.0005) && V.flipped && V.texturePx == 2048, "夏露露村：每米 46.8114 世界单位（1 底图像素 = 8 单位），旋转 180°，贴图 2048");
        check(near(V.metersToUnits(100) / 8, 585.14, 0.01), "夏露露村 100 米 = 585 个底图像素");
        double[][] vs = {{16.377, -19.722, 169.600, -816.048}, {45.29, -52.36, -1183.864, -2343.879},
                {45.888, -59.16, -1211.856, -2662.192}, {11.22, -84.794, 411.008, -3862.16}, {6.45, -63.05, 634.296, -2844.288}};
        boolean vall = true;
        double worst = 0;
        for (double[] r : vs) {
            double[] q = V.fromGame(r[0], r[1]);
            worst = Math.max(worst, Math.max(Math.abs(q[0] - r[2]), Math.abs(q[1] - r[3])));
            double[] b = V.toGame(r[2], r[3]);
            vall &= near(b[0], r[0], 0.01) && near(b[1], r[1], 0.01);
        }
        check(worst < 0.05, "夏露露村 5 个真实点：游戏坐标 → 世界坐标，最大误差 " + String.format("%.3f", worst) + "（要求 <0.05）");
        check(vall, "夏露露村：世界坐标 → 游戏坐标来回一致");
        double[] v0 = V.fromGame(V.offX, V.offZ), v1 = V.fromGame(V.offX + 1, V.offZ + 1);
        check(near(v0[0], 0, 1e-9) && near(v0[1], 0, 1e-9), "夏露露村：mapOffset 对应世界原点");
        check(v1[0] < 0 && v1[1] > 0, "夏露露村：往游戏 +x 走，世界 x 变小；往 +z 走，世界 y 变大（和野外相反）");
        double[] x1 = X.fromGame(X.offX + 1, X.offZ + 1);
        check(x1[0] > 0 && x1[1] < 0, "野外：往游戏 +x 走，世界 x 变大；往 +z 走，世界 y 变小");

        // 小地图缩放初值：同一个「贴图像素 / u」，按各图贴图和拼好的底图换算
        check(near(X.basePxPerU(4096), 1.3675, 0.0005) && near(F.basePxPerU(4096), 1.3675, 0.0005), "野外 z6 底图（4096）：1u = 1.3675 底图像素");
        check(near(X.basePxPerU(2048), 0.6838, 0.0005), "野外 z5 底图（2048）：1u = 0.684 底图像素");
        check(near(V.basePxPerU(2048), 2.735, 0.0005), "夏露露村底图（2048）：1u = 2.735 底图像素");
        // 米 / u = 底图像素 / u × 每底图像素的世界单位 ÷ 每米世界单位（野外 z6 每像素 4 单位，村里每像素 8）
        check(near(V.basePxPerU(2048) * 8 / V.unitsPerMeter, 0.4674, 0.001) && near(X.basePxPerU(4096) * 4 / X.unitsPerMeter, 0.7012, 0.001),
                "每个 u 对应的米数：夏露露村 0.467、新芽山谷 0.701（村里的小地图看得更细）");
    }

    // ---------------------------------------------------------------- 位图
    static void mapTests() {
        section("迷雾位图：擦圆、换日、落盘格式");
        FogMap m = new FogMap(X, 4);
        check(m.n == 525 || m.n == 526, "新芽山谷 4 米一格，每边 " + m.n + " 格");
        int added = m.eraseDisc(FogMap.Layer.SEEN, 0, 0, X.metersToUnits(100));
        double ideal = Math.PI * 25 * 25;
        check(Math.abs(added - ideal) / ideal < 0.02, "半径 100 米的圆擦掉 " + added + " 格（理论 " + (int) ideal + "，误差 <2%）");
        check(m.erased(FogMap.Layer.SEEN, X.metersToUnits(96), 0) && !m.erased(FogMap.Layer.SEEN, X.metersToUnits(104), 0), "圆内 96 米擦了、104 米没擦（4 米一格，边界有 ±2.8 米的量化误差）");
        check(m.eraseDisc(FogMap.Layer.SEEN, 0, 0, X.metersToUnits(100)) == 0, "同一个圆再擦一次，没有新增");
        check(!m.erased(FogMap.Layer.SHOWN, 0, 0), "两层互不影响：只擦 SEEN，SHOWN 还是雾");
        check(m.eraseDisc(FogMap.Layer.SEEN, 8192, 8192, X.metersToUnits(100)) > 0 && m.eraseDisc(FogMap.Layer.SEEN, 9000, 9000, 50) == 0, "圆压在地图边缘只擦界内；完全在界外不报错、不擦");
        check(near(m.erasedAreaM2(FogMap.Layer.SEEN), m.erasedCells(FogMap.Layer.SEEN) * 16, 1e-6), "已擦面积 = 格数 × 16 平方米");
        // 夏露露村：只有 350 米见方，100 米半径的圆直径就占地图的一半多
        FogMap vm = new FogMap(MapCal.SHALULU, 4);
        check(vm.n == 87 || vm.n == 88, "夏露露村 4 米一格，每边 " + vm.n + " 格");
        double[] vc = MapCal.SHALULU.fromGame(MapCal.SHALULU.offX + 10, MapCal.SHALULU.offZ + 10);
        int vadded = vm.eraseDisc(FogMap.Layer.SEEN, vc[0], vc[1], MapCal.SHALULU.metersToUnits(100));
        check(Math.abs(vadded - ideal) / ideal < 0.02, "夏露露村半径 100 米的圆擦掉 " + vadded + " 格（理论 " + (int) ideal + "，误差 <2%）");

        // 换日：每天 4 点
        long t0359 = java.time.ZonedDateTime.of(2026, 12, 16, 3, 59, 0, 0, java.time.ZoneOffset.ofHours(8)).toInstant().toEpochMilli();
        long t0400 = t0359 + 60000;
        long t2359 = java.time.ZonedDateTime.of(2026, 12, 16, 23, 59, 0, 0, java.time.ZoneOffset.ofHours(8)).toInstant().toEpochMilli();
        long next0359 = java.time.ZonedDateTime.of(2026, 12, 17, 3, 59, 0, 0, java.time.ZoneOffset.ofHours(8)).toInstant().toEpochMilli();
        long k1 = FogMap.dayKey(t0359, 480, 4), k2 = FogMap.dayKey(t0400, 480, 4);
        check(k1 + 1 == k2 && FogMap.dayKey(t2359, 480, 4) == k2 && FogMap.dayKey(next0359, 480, 4) == k2, "游戏日按本地 04:00 换日（UTC+8：03:59 是前一天，04:00 起到次日 03:59 同一天）");
        FogMap d = new FogMap(F, 4);
        d.rollover(k2);
        d.eraseDisc(FogMap.Layer.SEEN, 0, 0, 500);
        check(!d.rollover(k2) && d.erasedCells(FogMap.Layer.SEEN) > 0, "同一天 rollover 不清空");
        check(d.rollover(k2 + 1) && d.erasedCells(FogMap.Layer.SEEN) == 0 && d.dayKey() == k2 + 1, "换日 rollover 清空两层");

        try {
            FogMap e = new FogMap(F, 4);
            e.rollover(12345);
            e.eraseDisc(FogMap.Layer.SEEN, 100, -200, 800);
            e.eraseDisc(FogMap.Layer.SHOWN, -300, 50, 400);
            byte[] b = e.encode();
            FogMap r = FogMap.decode(b, F, 4);
            check(r != null && r.erasedCells(FogMap.Layer.SEEN) == e.erasedCells(FogMap.Layer.SEEN) && r.erasedCells(FogMap.Layer.SHOWN) == e.erasedCells(FogMap.Layer.SHOWN)
                    && r.dayKey() == 12345 && r.erased(FogMap.Layer.SEEN, 100, -200), "编码 / 解码一致（格数、日编号、具体格子）");
            check(b.length < 20000, "压缩后只有 " + b.length + " 字节（几十万格、擦了两个圆）");
            check(FogMap.decode(b, F, 5) == null && FogMap.decode(b, X, 4) == null, "格子大小或地图对不上的存档不读，返回 null");
        } catch (Exception ex) {
            check(false, "序列化抛异常：" + ex);
        }
    }

    // ---------------------------------------------------------------- 路径 → 迷雾
    static void trackerTests() {
        section("迷雾：真实覆盖 + 沿路径滞后的显示");
        double mpu = X.unitsPerMeter;
        // 向东直走 400 米，4.1 米/秒
        FogMap m = new FogMap(X, 4);
        FogTracker t = new FogTracker(X, m);
        long tt = walkEast(t, -1500, 0, 4.1, 400, 0, mpu);
        double endX = -1500 + 400 * mpu;
        check(t.segments() == 1 && t.active(), "连续 400 米是一段路径");
        boolean ok = m.erased(FogMap.Layer.SEEN, endX, 96 * mpu) && !m.erased(FogMap.Layer.SEEN, endX, 104 * mpu)
                && m.erased(FogMap.Layer.SEEN, -1500 + 200 * mpu, -96 * mpu) && !m.erased(FogMap.Layer.SEEN, -1500 + 200 * mpu, -104 * mpu);
        check(ok, "真实覆盖是一条以路径为中轴、半径 100 米的带子（侧面 96 米擦了、104 米没擦）");
        check(m.erased(FogMap.Layer.SEEN, -1500 - 96 * mpu, 0) && !m.erased(FogMap.Layer.SEEN, -1500 - 104 * mpu, 0), "起点后方 96 米擦了、104 米没擦（起点那个圆）");
        check(m.erased(FogMap.Layer.SEEN, endX + 96 * mpu, 0) && !m.erased(FogMap.Layer.SEEN, endX + 104 * mpu, 0), "终点前方 96 米擦了（游戏确实看得到）、104 米没擦");

        double lag = Math.hypot(endX - t.lagX(), 0 - t.lagY()) / mpu;
        check(near(lag, 100 * 2.0 / 3.0, 1.0), "显示圆的圆心落后角色 " + String.format("%.1f", lag) + " 米（目标 66.7 米 = 2/3 半径，直线行走时）");
        check(m.erased(FogMap.Layer.SHOWN, endX + 30 * mpu, 0) && !m.erased(FogMap.Layer.SHOWN, endX + 40 * mpu, 0),
                "角色前方 30 米已擦、40 米还是雾（圆往前只伸出 1/3 半径）——走路时前方留着雾");
        check(m.erased(FogMap.Layer.SHOWN, endX - 160 * mpu, 0), "角色身后 160 米的显示雾也擦了（圆往后伸出 5/3 半径）");
        check(!m.erased(FogMap.Layer.SHOWN, endX + 40 * mpu, 0) && m.erased(FogMap.Layer.SEEN, endX + 40 * mpu, 0), "同一个点：显示还是雾、真实覆盖已擦——两层分开存，真实覆盖不被偏移带坏");
        check(subset(m), "显示层是真实覆盖的子集（逐格核对）");

        t.flush();
        check(m.erased(FogMap.Layer.SHOWN, endX + 96 * mpu, 0), "flush 之后显示的雾追上角色：前方 96 米也擦了");
        check(subset(m), "flush 后显示层仍是真实覆盖的子集");

        // 站定追上
        FogMap m2 = new FogMap(X, 4);
        FogTracker t2 = new FogTracker(X, m2);
        long u = walkEast(t2, -1500, 0, 4.1, 300, 0, mpu);
        double ex = -1500 + 300 * mpu;
        check(!m2.erased(FogMap.Layer.SHOWN, ex + 50 * mpu, 0), "走的时候前方 50 米是雾");
        for (int i = 1; i <= 10; i++) { u += 1000; t2.onFix(Fix.at(ex + (i % 2) * 0.5, 0.3, 0.9, u), u); }
        check(m2.erased(FogMap.Layer.SHOWN, ex + 96 * mpu, 0), "站定 8 秒后显示的雾追上角色（四周 100 米都擦了）");
        check(t2.segments() == 1, "站定抖动没有开新的一段");

        // 抖动不会让路径虚长（圆心不会乱爬）
        FogMap m3 = new FogMap(X, 4);
        FogTracker t3 = new FogTracker(X, m3);
        t3.params.catchUpMs = 0;
        long v = 0;
        for (int i = 0; i < 200; i++) { v += 1000; t3.onFix(Fix.at(100 + (i % 3) * 0.6 * mpu * 0.5, (i % 2) * 0.4 * mpu, 0.9, v), v); }
        check(near(t3.lagX(), 100, 1e-6) && near(m3.erasedAreaM2(FogMap.Layer.SEEN), Math.PI * 100 * 100, Math.PI * 100 * 100 * 0.03),
                "站着不动 200 秒、每次抖 ±0.3 米：圆心不动，只擦出一个圆");

        // 拐弯：先向东 300 米再向北 300 米，显示层仍是真实覆盖的子集
        FogMap m4 = new FogMap(X, 4);
        FogTracker t4 = new FogTracker(X, m4);
        long w = walkEast(t4, -1500, 0, 4.1, 300, 0, mpu);
        double cx = -1500 + 300 * mpu, cy = 0;
        for (int i = 0; i < 80; i++) { cy -= 4.1 * mpu; w += 1000; t4.onFix(Fix.at(cx, cy, 0.9, w), w); }
        check(subset(m4), "L 形路径（拐 90 度）：显示层仍是真实覆盖的子集（没有擦出游戏没扫到的地方）");
        double lagToChar = Math.hypot(cx - t4.lagX(), cy - t4.lagY()) / mpu;
        check(lagToChar > 40 && lagToChar <= 100 * 2.0 / 3.0 + 1.0, "拐弯后显示圆心仍在走过的路径上，离角色 " + String.format("%.1f", lagToChar) + " 米（不超过 66.7）");

        // 传送：断开，不在两头之间连线，旧段先补擦
        FogMap m5 = new FogMap(X, 4);
        FogTracker t5 = new FogTracker(X, m5);
        long a = walkEast(t5, -3000, 0, 4.1, 200, 0, mpu);
        double ox = -3000 + 200 * mpu;
        t5.onFix(Fix.at(ox + 1500, 800, 0.9, a + 1000), a + 1000);
        check(t5.segments() == 2, "跳变 1500 米 / 1 秒判为传送，开新的一段");
        check(!m5.erased(FogMap.Layer.SEEN, ox + 750, 400), "传送的中点没有被擦（不在两头之间连线）");
        check(m5.erased(FogMap.Layer.SHOWN, ox + 96 * mpu, 0), "传送前旧一段先补擦完：断点前方 96 米的显示雾已擦");
        check(m5.erased(FogMap.Layer.SEEN, ox + 1500, 800), "新一段从落点开始擦");

        // 丢失与低置信
        FogMap m6 = new FogMap(X, 4);
        FogTracker t6 = new FogTracker(X, m6);
        long b = walkEast(t6, -1000, 0, 4.1, 100, 0, mpu);
        int before = m6.erasedCells(FogMap.Layer.SEEN);
        for (int i = 1; i <= 3; i++) t6.onFix(Fix.lost(b + i * 1000), b + i * 1000);
        check(t6.active() && m6.erasedCells(FogMap.Layer.SEEN) == before, "丢了 3 秒还没超过 4 秒：这一段保持，不擦也不乱补");
        t6.onFix(Fix.lost(b + 6000), b + 6000);
        check(!t6.active(), "丢了超过 4 秒：这一段断开");
        long c = b + 7000;
        t6.onFix(Fix.at(5000, 5000, 0.1, c), c);
        check(!t6.active() && m6.erasedCells(FogMap.Layer.SEEN) == before, "置信 0.1 的定位不进覆盖");
        t6.onFix(Fix.at(-1000, 0, 0.9, c + 1000), c + 1000);
        check(t6.active() && t6.segments() == 2, "之后恢复定位：开新的一段");

        // 一小时（3600 次定位）蛇形走一遍：时间和内存都不该成问题
        FogMap m7 = new FogMap(F, 4);
        FogTracker t7 = new FogTracker(F, m7);
        long t0 = System.nanoTime();
        double x = -7000, y = -7000, dirX = 1;
        long q = 0;
        for (int i = 0; i < 3600; i++) {
            x += dirX * 8.0 * F.unitsPerMeter;
            if (x > 7000 || x < -7000) { dirX = -dirX; y += 600; x = Math.max(-7000, Math.min(7000, x)); }
            q += 1000;
            t7.onFix(Fix.at(x, y, 0.9, q), q);
        }
        long ms = (System.nanoTime() - t0) / 1000000;
        check(ms < 5000 && subset(m7), "蛇形走 1 小时（3600 次定位，8 米/秒）：耗时 " + ms + " ms，显示层仍是真实覆盖的子集");
    }

    /** 显示层所有已擦的格子，真实覆盖层里都擦了 */
    static boolean subset(FogMap m) {
        for (int j = 0; j < m.n; j++)
            for (int i = 0; i < m.n; i++)
                if (m.erasedCell(FogMap.Layer.SHOWN, i, j) && !m.erasedCell(FogMap.Layer.SEEN, i, j)) return false;
        return true;
    }

    // ---------------------------------------------------------------- 渲染 / 落盘
    static void renderAndFileTests() {
        section("迷雾：渲染成半透明深色图、按天落盘");
        FogMap m = new FogMap(F, 4);
        double r = F.metersToUnits(100);
        m.eraseDisc(FogMap.Layer.SEEN, 0, 0, r);
        int w = 160, h = 160;
        double upp = r * 2.4 / w;       // 视口宽 = 2.4 个半径
        int[] px = new int[w * h];
        FogRender.render(m, FogMap.Layer.SEEN, px, w, h, 0, 0, upp, 0x101820, 200);
        int center = px[(h / 2) * w + w / 2] >>> 24, corner = px[0] >>> 24, edge = px[(h / 2) * w + (int) (w / 2 + r / upp)] >>> 24;
        check(center == 0 && corner == 200, "圆心处完全透明（擦掉了）、视口角上是满雾 alpha=200");
        check(edge > 20 && edge < 180, "圆边缘处是柔边（alpha=" + edge + "，在 0 和 200 之间）");
        boolean mono = true;
        int prev = -1;
        for (int x = w / 2; x < w; x++) { int a = px[(h / 2) * w + x] >>> 24; if (a < prev) mono = false; prev = a; }
        check(mono, "从圆心往外 alpha 单调不降（没有环状伪影）");
        check((px[(h / 2) * w + w / 2] & 0xFFFFFF) == 0x101820, "雾色是传入的深色");
        int[] base = new int[w * h];
        java.util.Arrays.fill(base, 0xFFC0A060);
        FogRender.over(base, px);
        check(base[0] != 0xFFC0A060 && (base[0] & 0xFF) < 0x60 && base[(h / 2) * w + w / 2] == 0xFFC0A060, "盖到底图上：雾区变暗、擦掉的圆内底图原样");
        int[] empty = new int[16 * 16];
        FogRender.render(new FogMap(F, 4), FogMap.Layer.SEEN, empty, 16, 16, 9000, 9000, 10, 0x000000, 150);
        check(empty[0] >>> 24 == 150 && empty[255] >>> 24 == 150, "视口完全在地图外：全是雾，不越界");

        try {
            File dir = java.nio.file.Files.createTempDirectory("fogtest").toFile();
            FogMap a = new FogMap(F, 4);
            a.rollover(777);
            a.eraseDisc(FogMap.Layer.SEEN, 50, 60, 300);
            FogFiles.save(dir, a);
            FogMap same = FogFiles.loadOrNew(dir, F, 4, 777);
            check(same.erasedCells(FogMap.Layer.SEEN) == a.erasedCells(FogMap.Layer.SEEN) && same.erased(FogMap.Layer.SEEN, 50, 60), "同一天读回来：迷雾还在");
            FogMap next = FogFiles.loadOrNew(dir, F, 4, 778);
            check(next.erasedCells(FogMap.Layer.SEEN) == 0 && next.dayKey() == 778, "隔天读：自动清空（每天重置）");
            FogMap other = FogFiles.loadOrNew(dir, X, 4, 777);
            check(other.erasedCells(FogMap.Layer.SEEN) == 0, "另一张地图没有自己的存档：空图，不会读到别的地图的雾");
            java.nio.file.Files.write(FogFiles.file(dir, F).toPath(), new byte[]{1, 2, 3});
            FogMap bad = FogFiles.loadOrNew(dir, F, 4, 777);
            check(bad.erasedCells(FogMap.Layer.SEEN) == 0, "存档损坏：当作没有，不崩");
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        } catch (Exception ex) {
            check(false, "落盘测试抛异常：" + ex);
        }
    }
}
