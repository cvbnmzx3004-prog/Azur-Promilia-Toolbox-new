import com.azp.defog.mapnav.BaseMap;
import com.azp.defog.mapnav.BigMapAligner;
import com.azp.defog.mapnav.BigMapArrow;
import com.azp.defog.mapnav.BigMapDetector;
import com.azp.defog.mapnav.BigMapSpectrum;
import com.azp.defog.mapnav.BigMapWatch;
import com.azp.defog.mapnav.DayMarks;
import com.azp.defog.mapnav.MapCal;
import com.azp.defog.mapnav.Plane;
import com.azp.defog.mapnav.SiteMap;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.PerfGovernor;
import com.azp.defog.vision.SceneGrid;

import java.util.Random;

/**
 * 大地图自动校准 / 性能调节 的自检（纯 Java）：
 *   · 边框判断（BigMapDetector）：合成的「米色边框」画面认得出，游戏画面 / 噪声 / 只有一两条边像的认不出，浮窗盖住的边不算；
 *   · 状态机（BigMapWatch）：连续两次才开始、锁定后不再校准、失败重试 3 次、兜底的退避；
 *   · 判定（BigMapWatch.judge）：位置和上次吻合才采用，拖动过地图 / 传送过的不采用；
 *   · 对齐（BigMapAligner）：合成地形上按不同缩放、夹边、先验偏移还原镜头中心；
 *   · 性能倍率（PerfGovernor）。
 * 真实截图上的验证（5 张大地图截图 + 视频里 70 多张大地图画面）在 docs/大地图自动校准与识别频率.md 里，截图属于游戏素材，不进工具包。
 */
public class BigMapTests {

    static void check(boolean ok, String what) { SelfTest.check(ok, what); }
    static void section(String s) { SelfTest.section(s); }

    // ------------------------------------------------------------ 边框

    static Frame thumb(int w, int h, int color, int border, long seed, int noiseAmp) {
        Random r = new Random(seed);
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            boolean edge = x < border || y < border || x >= w - border || y >= h - border;
            int c;
            if (edge) c = color;
            else {
                int g = 40 + r.nextInt(180);
                c = 0xFF000000 | g << 16 | (g * 3 / 4) << 8 | (g / 2);
            }
            px[y * w + x] = c;
        }
        return new Frame(px, w, h, w * 4, h * 4, 0, 0);
    }

    static final int FRAME = 0xFF000000 | 176 << 16 | 161 << 8 | 123;

    static void detector() {
        section("大地图边框判断");
        Frame ok = thumb(400, 179, FRAME, 1, 1, 0);
        BigMapDetector.Reading r = BigMapDetector.read(ok, null);
        check(r.yes && r.mean > 0.99, "四边都是米色边框 → 像大地图（" + r + "）");
        Frame off = thumb(400, 179, 0xFF000000 | 190 << 16 | 175 << 8 | 135, 1, 1, 0);
        check(BigMapDetector.read(off, null).yes, "颜色偏一点（每通道 ≤15）仍认得出");
        Frame far = thumb(400, 179, 0xFF000000 | 120 << 16 | 120 << 8 | 120, 1, 1, 0);
        check(!BigMapDetector.read(far, null).yes, "边框是灰色 → 不是");
        Frame none = thumb(400, 179, 0xFF000000 | 30 << 16 | 60 << 8 | 90, 0, 1, 0);
        check(!BigMapDetector.read(none, null).yes, "没有边框的画面 → 不是");
        // 只有上下两条边像：左右不像
        Frame tb = thumb(400, 179, FRAME, 1, 2, 0);
        for (int y = 0; y < 179; y++) { tb.px[y * 400] = 0xFF204060; tb.px[y * 400 + 399] = 0xFF204060; }
        check(!BigMapDetector.read(tb, null).yes, "只有上下两条边像 → 不是（最差一边 0）");
        // 左边框被浮窗盖住 60%：这一边不参与，其余三边仍然成立
        Frame cover = thumb(400, 179, FRAME, 1, 3, 0);
        for (int y = 0; y < 120; y++) cover.px[y * 400] = 0xFFFFFFFF;
        float[][] mk = {{0f, 0f, 0.05f, 0.7f}};
        check(!BigMapDetector.read(cover, null).yes || BigMapDetector.read(cover, null).min < 0.6, "没有屏蔽时，左边被盖住一大块会拉低");
        check(BigMapDetector.read(cover, mk).yes, "屏蔽浮窗矩形后恢复成立");
        // 80% 的边被盖住：这一边不算，不会因为「全被盖」而误判成立
        float[][] big = {{0f, 0f, 1f, 1f}};
        check(!BigMapDetector.read(ok, big).yes, "整屏都被盖住 → 不下结论");
        // 随机噪声
        Random rnd = new Random(5);
        int bad = 0;
        for (int i = 0; i < 200; i++) {
            Frame n = thumb(400, 179, 0xFF000000 | rnd.nextInt(0xFFFFFF), 1, 100 + i, 0);
            if (BigMapDetector.read(n, null).yes) bad++;
        }
        check(bad <= 2, "200 张随机颜色边框的画面里误判 ≤ 2（" + bad + "）");
        check(!BigMapDetector.read(null, null).yes && !BigMapDetector.read(Frame.whole(new int[4], 2, 2), null).yes, "空帧 / 太小的帧不报错、不成立");
    }

    // ------------------------------------------------------------ 状态机

    static void watch() {
        section("大地图自动校准：状态机");
        BigMapWatch w = new BigMapWatch();
        long t = 1000;
        check(w.onScene(false, t) == BigMapWatch.Act.NONE && w.state() == BigMapWatch.State.IDLE, "没看到地图：待机");
        check(w.onScene(true, t += 2000) == BigMapWatch.Act.NONE, "第一次看到：还不动手（要连续两次，防一闪而过）");
        check(w.onScene(false, t += 2000) == BigMapWatch.Act.NONE, "中间断了一次：重新数");
        w.onScene(true, t += 2000);
        check(w.onScene(true, t += 2000) == BigMapWatch.Act.ALIGN && w.state() == BigMapWatch.State.ALIGNING, "连续两次：开始校准");
        check(w.onScene(true, t += 1000) == BigMapWatch.Act.NONE, "校准进行中：不重复发起");
        w.onResult(BigMapWatch.Verdict.FAIL, t += 3000);
        check(w.state() == BigMapWatch.State.RETRY_WAIT, "没对上：等一会重试");
        check(w.onScene(true, t + 500) == BigMapWatch.Act.NONE, "没到重试时间：不动");
        check(w.onScene(true, t += 1600) == BigMapWatch.Act.ALIGN, "到时间：第 2 次尝试");
        w.onResult(BigMapWatch.Verdict.FAIL, t += 3000);
        check(w.onScene(true, t += 1600) == BigMapWatch.Act.ALIGN, "第 3 次尝试");
        w.onResult(BigMapWatch.Verdict.FAIL, t += 3000);
        check(w.state() == BigMapWatch.State.GIVEUP, "3 次都没对上：放弃这一次");
        check(w.onScene(true, t += 5000) == BigMapWatch.Act.NONE, "放弃后地图还开着：不再试");
        w.onScene(false, t += 2000);
        check(w.state() == BigMapWatch.State.GIVEUP, "只看不到一次：还不算关了");
        w.onScene(false, t += 2000);
        check(w.state() == BigMapWatch.State.IDLE, "连续两次看不到：回待机");

        // 成功后锁定：地图开着再也不校准（用户拖动地图后角色就不在屏幕中心了）
        w.onScene(true, t += 2000); check(w.onScene(true, t += 2000) == BigMapWatch.Act.ALIGN, "新一次打开：又能校准");
        w.onResult(BigMapWatch.Verdict.ACCEPT, t += 2000);
        check(w.state() == BigMapWatch.State.LOCKED, "校准成功：锁定");
        boolean again = false;
        for (int i = 0; i < 30; i++) if (w.onScene(true, t += 2000) == BigMapWatch.Act.ALIGN) again = true;
        check(!again, "锁定期间地图一直开着：不再校准");
        w.onScene(false, t += 2000); w.onScene(true, t += 2000); w.onScene(false, t += 2000);
        check(w.state() == BigMapWatch.State.LOCKED, "看不到、又看到：计数被打断，仍然锁定");
        w.onScene(false, t += 2000); w.onScene(false, t += 2000);
        check(w.state() == BigMapWatch.State.IDLE, "连续两次看不到：解锁");

        // 位置不可信：同样锁定
        w.onScene(true, t += 2000); w.onScene(true, t += 2000);
        w.onResult(BigMapWatch.Verdict.REJECT_FAR, t += 2000);
        check(w.state() == BigMapWatch.State.LOCKED, "位置相差太远（拖动过 / 传送）：不采用，也不反复试");
        w.reset();
        check(w.state() == BigMapWatch.State.IDLE, "reset 回待机");
        w.onResult(BigMapWatch.Verdict.ACCEPT, t);
        check(w.state() == BigMapWatch.State.IDLE, "没在校准时收到结果：忽略");

        // 兜底
        BigMapWatch f = new BigMapWatch();
        t = 100000;
        check(f.onMinimapLost(5000, t) == BigMapWatch.Act.NONE, "小地图才丢 5 秒：不兜底");
        check(f.onMinimapLost(12000, t) == BigMapWatch.Act.ALIGN, "丢了 12 秒且线索从没出现：试一次");
        f.onResult(BigMapWatch.Verdict.FAIL, t += 5000);
        check(f.state() == BigMapWatch.State.IDLE, "兜底失败：回待机（不等「地图关了」的信号）");
        check(f.onMinimapLost(30000, t += 10000) == BigMapWatch.Act.NONE, "间隔没到 20 秒：不再试");
        check(f.onMinimapLost(60000, t += 15000) == BigMapWatch.Act.ALIGN, "过了 20 秒：再试");
        f.onResult(BigMapWatch.Verdict.FAIL, t += 3000);
        check(f.onMinimapLost(90000, t += 30000) == BigMapWatch.Act.NONE, "第二次之后间隔翻倍（40 秒）：30 秒不行");
        check(f.onMinimapLost(120000, t += 12000) == BigMapWatch.Act.ALIGN, "40 秒到了：再试");
        BigMapWatch s2 = new BigMapWatch();
        s2.onScene(true, 0); s2.onScene(true, 2000); s2.onResult(BigMapWatch.Verdict.FAIL, 3000);
        s2.reset();
        check(s2.sceneEverSeen() && s2.onMinimapLost(99999, 500000) == BigMapWatch.Act.NONE, "看到过边框的机器：永远不兜底");
        BigMapWatch c = new BigMapWatch();
        long maxGap = 0, last = -1, now = 0;
        int runs = 0;
        for (int i = 0; i < 4000; i++) {            // 每 1 秒问一次，共 4000 秒
            now += 1000;
            if (c.onMinimapLost(100000, now) == BigMapWatch.Act.ALIGN) {
                runs++; c.onResult(BigMapWatch.Verdict.FAIL, now);
                if (last >= 0) maxGap = Math.max(maxGap, now - last);
                last = now;
            }
        }
        check(runs >= 10 && maxGap <= 121000, "兜底间隔有上限（2 分钟）：4000 秒里试了 " + runs + " 次，最长间隔 " + maxGap / 1000 + " 秒");
    }

    // ------------------------------------------------------------ 判定

    static void judge() {
        section("大地图校准：结果取舍");
        double mpx = 30;
        check(BigMapWatch.judge(false, 0, 0, 1.5, 1612, mpx) == BigMapWatch.Verdict.FAIL, "没对上 = 失败");
        check(BigMapWatch.judge(true, Double.NaN, -1, 1.5, 1612, mpx) == BigMapWatch.Verdict.ACCEPT_LOW, "没有上次位置：采用，可信度低");
        check(BigMapWatch.judge(true, 30, 60000, 1.5, 1612, mpx) == BigMapWatch.Verdict.ACCEPT_LOW, "上次位置太旧（> 30 秒）：当作没有");
        check(BigMapWatch.judge(true, 50, 2000, 1.5, 1612, mpx) == BigMapWatch.Verdict.ACCEPT, "和上次位置只差 50 像素：可信");
        check(BigMapWatch.judge(true, 400, 2000, 1.5, 1612, mpx) == BigMapWatch.Verdict.REJECT_FAR, "差 400 像素、才过 2 秒：不采用（可能拖动过地图）");
        check(BigMapWatch.judge(true, 350, 10000, 1.5, 1612, mpx) == BigMapWatch.Verdict.ACCEPT, "10 秒里最快能走 300 像素：差 350 还说得通");
        check(BigMapWatch.judge(true, 500, 10000, 1.5, 1612, mpx) == BigMapWatch.Verdict.REJECT_FAR, "差 500 超出 10 秒能走的距离：不采用");
        check(BigMapWatch.judge(true, 400, 0, 0.394, 1612, mpx) == BigMapWatch.Verdict.ACCEPT, "最小缩放时（1 屏幕像素 = 2.5 底图像素）容差跟着放大");
    }

    // ------------------------------------------------------------ 对齐

    /** 在底图 plane 上以 (cx,cy)、缩放 s 渲染一屏（1612×720），再盖几块「界面」 */
    static Frame screen(Plane world, double cx, double cy, double s, long seed) {
        int W = 1612, H = 720;
        int[] px = new int[W * H];
        Random r = new Random(seed);
        for (int Y = 0; Y < H; Y++) for (int X = 0; X < W; X++) {
            double lum = MapnavTests.bilinear(world, cx + (X - W / 2.0) / s, cy + (Y - H / 2.0) / s) + (r.nextDouble() - 0.5) * 4;
            px[Y * W + X] = MapnavTests.rgb(lum, 0);
        }
        // 四周的界面：顶栏文字、右侧按钮、右下大图标、底部缩放条
        for (int Y = 0; Y < 40; Y++) for (int X = 40; X < 260; X++) px[Y * W + X] = 0xFFF4F4F0;
        for (int Y = 200; Y < 330; Y++) for (int X = W - 90; X < W - 20; X++) px[Y * W + X] = 0xFF22304A;
        for (int Y = H - 90; Y < H - 10; Y++) for (int X = W - 200; X < W - 20; X++) px[Y * W + X] = 0xFFE8D8B0;
        for (int Y = H - 36; Y < H - 28; Y++) for (int X = 300; X < 560; X++) px[Y * W + X] = 0xFFFFFFFF;
        // 中间的角色箭头（一小团金色）
        for (int Y = -9; Y <= 9; Y++) for (int X = -9; X <= 9; X++) if (X * X + Y * Y <= 81) px[(H / 2 + Y) * W + W / 2 + X] = 0xFFE8B030;
        return Frame.whole(px, W, H);
    }

    static void aligner() {
        section("大地图对齐（合成地形）");
        int side = 2048;
        Plane world = MapnavTests.world(11, side, side);
        BaseMap map = new BaseMap("syn", world, 2.735, 0, 0, 8);
        double sMin = 1612.0 / side;                 // 整张图铺满屏幕宽度
        double[][] cases = {
                // 中心 x, y, 缩放, 先验 x, y
                {1000, 900, 1.05, 1020, 880},          // 普通缩放
                {1000, 900, 1.9, 1100, 950},           // 放大，先验偏 100+ 像素
                {1024, 700, sMin * 1.0, 1100, 760},    // 最小缩放：x 方向整张图都在屏幕里（夹边）
                {600, 1300, 1.3, 1000, 900},           // 先验离真值 ~600 像素
        };
        for (double[] c : cases) {
            Frame f = screen(world, c[0], c[1], c[2], (long) c[0]);
            long t0 = System.nanoTime();
            BigMapAligner.Result r = BigMapAligner.align(f, map, c[3], c[4]);
            long ms = (System.nanoTime() - t0) / 1000000;
            String tag = String.format("缩放 %.2f 中心(%.0f,%.0f)", c[2], c[0], c[1]);
            if (r == null) { check(false, tag + "：没对上"); continue; }
            double e = Math.hypot(r.centerX - c[0], r.centerY - c[1]);
            // 夹边方向上屏幕中心本来就不是唯一可定的（整张图都在屏幕里）：只比能定的方向
            boolean clampX = 2 * (1612 / 2.0 / c[2]) >= side - 3;
            double ex = clampX ? 0 : Math.abs(r.centerX - c[0]), ey = Math.abs(r.centerY - c[1]);
            check(ex < 2.0 && ey < 2.0, tag + "：中心误差 (" + String.format("%.1f,%.1f", r.centerX - c[0], r.centerY - c[1]) + ") 底图像素 < 2（" + ms + " ms）");
            check(Math.abs(r.scale / c[2] - 1) < 0.02, tag + "：缩放误差 " + String.format("%.1f%%", (r.scale / c[2] - 1) * 100) + " < 2%");
        }
        // 夹边：最小缩放时，被夹住的方向上角色位置取先验
        Frame fm = screen(world, 1024, 700, sMin, 77);
        BigMapAligner.Result rm = BigMapAligner.align(fm, map, 1100, 760);
        check(rm != null && rm.clampX && Math.abs(rm.baseX - 1100) < 2, "最小缩放：x 被夹住，角色 x 用先验（" + (rm == null ? "-" : String.format("%.1f", rm.baseX)) + "）");
        // 全图对齐（没有先验）
        Frame fg = screen(world, 900, 1000, 1.4, 5);
        BigMapAligner.Result rg = BigMapAligner.alignGlobal(fg, map, 0, null);
        check(rg != null && rg.global && Math.hypot(rg.centerX - 900, rg.centerY - 1000) < 3, "没有先验：全图对齐也能找到（" + (rg == null ? "-" : String.format("(%.1f,%.1f)", rg.centerX, rg.centerY)) + "）");
        // 假的：别的地形、纯色、噪声
        BigMapAligner.Result rf = BigMapAligner.align(screen(MapnavTests.world(99, side, side), 1000, 900, 1.2, 3), map, 1000, 900);
        check(rf == null, "另一张地形的画面：不会误对上");
        int[] flat = new int[1612 * 720]; java.util.Arrays.fill(flat, 0xFF405060);
        check(BigMapAligner.align(Frame.whole(flat, 1612, 720), map, 1000, 900) == null, "纯色画面：没对上");
        Random rn = new Random(4);
        int[] noise = new int[1612 * 720];
        for (int i = 0; i < noise.length; i++) { int g = rn.nextInt(256); noise[i] = 0xFF000000 | g << 16 | g << 8 | g; }
        check(BigMapAligner.align(Frame.whole(noise, 1612, 720), map, 1000, 900) == null, "噪声画面：没对上");
        Frame crop = new Frame(new int[100], 10, 10, 1612, 720, 0, 0);
        check(BigMapAligner.align(crop, map, 1000, 900) == null, "不是整屏的帧：没对上（不报错）");
        double[] ab = BigMapAligner.anchor(1024, 700, sMin, 1612, 720, side, 1100, 760, new boolean[2]);
        check(Math.abs(ab[0] - 1100) < 1e-9 && Math.abs(ab[1] - 700) < 1e-9, "anchor：被夹住的方向用先验，没夹住的方向用屏幕中心");
    }

    // ------------------------------------------------------------ 角色箭头

    /** 画一个和游戏里差不多的角色箭头：外形约 30×19u 的菱形，白边 + 金色 */
    static void drawArrow(Frame f, double ax, double ay, double deg) {
        double t = Math.toRadians(deg), ct = Math.cos(t), st = Math.sin(t);
        for (int y = (int) ay - 25; y <= ay + 25; y++) for (int x = (int) ax - 25; x <= ax + 25; x++) {
            if (x < 0 || y < 0 || x >= f.w || y >= f.h) continue;
            double p = (x - ax) * ct + (y - ay) * st, q = Math.abs((y - ay) * ct - (x - ax) * st);
            double half = p > 0 ? 9.4 * (18 - p) / 18 : 9.4 * (p + 12) / 12;      // 尖端 +18，最宽在 0，尾 -12
            if (p < -12 || p > 18 || q > half) continue;
            f.px[y * f.w + x] = half - q < 1.2 ? 0xFFFFFFFF : 0xFFFFC840;
        }
    }

    static void arrow() {
        section("大地图角色箭头（合成）");
        int side = 2048;
        Plane world = MapnavTests.world(11, side, side);
        BigMapSpectrum sp = BigMapSpectrum.of(new BaseMap("syn", world, 2.735, 0, 0, 8));
        int hit = 0;
        for (int d = 0; d < 360; d += 30) {
            Frame f = blankArrow(world); drawArrow(f, 1000, 300, d);
            BigMapArrow a = BigMapArrow.find(f, null);
            if (a != null && Math.hypot(a.x - 1000, a.y - 300) < 5 && !a.edge) hit++;
        }
        check(hit == 12, "12 个朝向都认得出（" + hit + "/12）");
        check(BigMapArrow.find(blankArrow(world), null) == null, "没有箭头的画面：不乱认");
        Frame f = blankArrow(world); drawArrow(f, 1000, 300, 45);
        BigMapAligner.Screen s = BigMapAligner.Screen.of(f, null);
        BigMapAligner.Result r = s.align(sp, Double.NaN, Double.NaN, 0, true);
        check(r != null && r.fromArrow() && Math.abs(r.baseX - (1000 + (1000 - 806) / 1.3)) < 5 && Math.abs(r.baseY - (900 + (300 - 360) / 1.3)) < 5,
                "角色不在画面中心（拖动过地图）：按箭头读出角色位置（" + r + "）");
        Frame e = blankArrow(world); drawArrow(e, 1000, 100, 45);
        BigMapArrow ea = BigMapArrow.find(e, null);
        check(ea != null && ea.edge, "贴着屏幕边的箭头：只当方向提示");
        check(BigMapArrow.find(f, new float[][]{{0.5f, 0.2f, 0.8f, 0.6f}}) == null, "被自己的浮窗盖住的箭头：不算");
        BigMapAligner.Result q = s.align(sp, Double.NaN, Double.NaN, 1.3, false);
        check(q != null && Math.abs(q.scale / 1.3 - 1) < 0.02, "带上次的缩放、只走快速通道也能对上");
    }

    static Frame blankArrow(Plane world) {
        Frame f = screen(world, 1000, 900, 1.3, 9);
        for (int y = 350; y <= 370; y++) for (int x = 796; x <= 816; x++) f.px[y * f.w + x] = 0xFF506040;   // 去掉 screen() 画的圆点
        return f;
    }

    // ------------------------------------------------------------ 联网星图坐标 / 当天标记

    static void site() {
        section("联网星图坐标换算 / 当天标记");
        // 公开素材包里网站自己的点位：{游戏 x, 游戏 z, 网站 lat, 网站 lng}
        Object[][] c = {{"xinaya", -175.516, 518.525, 6290.3832, 3368.41}, {"fulisi", 739.73, 1030.26, 5505.876, 4553.8673},
                {"shalulu", 11.22, -84.794, 1506.7698, 1075.3755}};
        for (Object[] o : c) {
            SiteMap s = SiteMap.of((String) o[0]);
            double[] w = MapCal.forId((String) o[0]).fromGame((Double) o[1], (Double) o[2]);
            double lat = s.lat(w[1]), lng = s.lng(w[0]);
            check(Math.abs(lat - (Double) o[3]) < 0.01 && Math.abs(lng - (Double) o[4]) < 0.01,
                    o[0] + " → " + s.siteId + String.format("：lat %.4f lng %.4f 和网站点位一致", lat, lng));
            check(Math.abs(s.worldX(lng) - w[0]) < 1e-6 && Math.abs(s.worldY(lat) - w[1]) < 1e-6, o[0] + "：换回来不变");
        }
        check(SiteMap.of("other") == null && SiteMap.of(null) == null, "网站没有的地图：null");
        DayMarks m = DayMarks.empty(100).toggle(10, 20, 50).toggle(500, 500, 50);
        check(m.size() == 2, "加两个标记");
        check(DayMarks.parse(m.serialize(), 100).serialize().equals(m.serialize()), "存取一致");
        check(DayMarks.parse(m.serialize(), 101).size() == 0, "过了一天作废");
        DayMarks d = m.toggle(12, 22, 50);
        check(d.size() == 1 && d.x(0) == 500, "在已有标记附近再点：去掉那个");
        check(DayMarks.parse("", 1).size() == 0 && DayMarks.parse("1,2", 1).size() == 0 && DayMarks.parse("1,NaN,3", 1).size() == 0, "坏数据：空，不报错");
        DayMarks full = DayMarks.empty(1);
        for (int i = 0; i < DayMarks.MAX + 5; i++) full = full.toggle(i * 100, 0, 1);
        check(full.size() == DayMarks.MAX, "有上限");
    }

    // ------------------------------------------------------------ 性能

    static void perf() {
        section("识别频率与性能：PerfGovernor");
        check(PerfGovernor.thermalFactor(0) == 1.0 && PerfGovernor.thermalFactor(-1) == 1.0, "不发热 / 未知：不放慢");
        check(PerfGovernor.thermalFactor(1) < PerfGovernor.thermalFactor(2) && PerfGovernor.thermalFactor(2) < PerfGovernor.thermalFactor(3)
                && PerfGovernor.thermalFactor(3) < PerfGovernor.thermalFactor(4), "越热放得越慢");
        check(PerfGovernor.deviceFactor(0, true, 80, false) == 1.5, "省电模式 ×1.5");
        check(PerfGovernor.deviceFactor(0, false, 10, false) == 1.4 && PerfGovernor.deviceFactor(0, false, 10, true) == 1.0, "电量低且没充电 ×1.4；在充电不算");
        check(PerfGovernor.deviceFactor(4, true, 3, false) <= 8.0, "叠加后封顶 8 倍");
        long d = PerfGovernor.interval(900, 1.0, 0, 0.35, 8000);
        check(d == 900, "耗时未知：就是基础间隔");
        d = PerfGovernor.interval(900, 1.0, 800, 0.35, 8000);
        check(d >= 2285 && d <= 2290, "单次 800 ms：间隔至少 2.3 秒（占用 ≤ 35%）（" + d + "）");
        check(PerfGovernor.interval(900, 1.0, 5000, 0.35, 8000) == 8000, "再慢也封顶（8 秒）");
        check(PerfGovernor.interval(900, 5.0, 0, 0.35, 3000) == 4500, "倍率放大后不会被封顶压回基础间隔以下");
        PerfGovernor g = PerfGovernor.shared();
        g.setUserMode(PerfGovernor.BALANCED); g.updateDevice(0, false, 100, true);
        check(g.multiplier() == 1.0 && g.reason().isEmpty(), "均衡档、手机状态好：倍率 1，无提示");
        g.setUserMode(PerfGovernor.SAVE);
        check(g.multiplier() > 1.5 && g.reason().contains("省电档"), "省电档：放慢并说明原因");
        g.setUserMode(PerfGovernor.SMOOTH);
        check(g.multiplier() < 1.0 && g.multiplier() >= 0.8, "流畅档：最多快 20%");
        g.updateDevice(3, false, 100, true);
        check(g.reason().contains("发热"), "发热时说明原因");
        g.setUserMode(99);
        check(g.userMode() == PerfGovernor.BALANCED, "非法档位回到均衡");
        g.setUserMode(PerfGovernor.BALANCED); g.updateDevice(0, false, 100, true);
    }

    public static void run() {
        detector();
        watch();
        judge();
        aligner();
        arrow();
        site();
        perf();
    }
}
