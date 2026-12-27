import com.azp.defog.mapnav.BaseMap;
import com.azp.defog.mapnav.Fix;
import com.azp.defog.mapnav.MapPack;
import com.azp.defog.mapnav.MapTracker;
import com.azp.defog.mapnav.MiniMapGeometry;
import com.azp.defog.mapnav.MiniPresence;
import com.azp.defog.mapnav.Plane;
import com.azp.defog.mapnav.UMap;
import com.azp.defog.vision.Frame;

/**
 * 飞行跟丢的回归自检（纯 Java，合成画面）。对应 2026-12-23 弗利斯飞行实录：
 * 飞进金黄色农田后「小地图在不在屏幕上」误判成不在，定位在可信度 100% 时被停掉；以及更快的飞行奇波一帧走得太远。
 */
public class FlightTests {

    static void check(boolean ok, String what) { SelfTest.check(ok, what); }

    static final MiniMapGeometry G = MiniMapGeometry.DEFAULT;

    /** 把合成小地图改成金黄农田的配色，中心画亮金箭头（颜色取自实录：地面 185,158,96，箭头 250,213,125） */
    static Frame farm(Frame f, boolean arrow) {
        int[] px = f.px.clone();
        java.util.Random rnd = new java.util.Random(noise++);        // 每帧噪声不同，图标位置不变（和实录一样）
        for (int dy = -70; dy <= 70; dy++) for (int dx = -70; dx <= 70; dx++) {
            int d = dx * dx + dy * dy;
            if (d > 70 * 70) continue;
            int o = (int) (G.cy + dy) * f.w + (int) (G.cx + dx), c = px[o];
            double l = (0.299 * ((c >> 16) & 255) + 0.587 * ((c >> 8) & 255) + 0.114 * (c & 255)) / 110.0;
            l = 0.25 + 0.75 * l + (rnd.nextDouble() - 0.5) * 0.03;
            px[o] = MapnavTests.clamp(Math.min(222, 188 * l)) << 16 | MapnavTests.clamp(160 * l) << 8 | MapnavTests.clamp(98 * l) | 0xFF000000;
            if (d <= 121) px[o] = arrow && d <= 15 ? 0xFFFAD57D : 0xFFBCA062;
        }
        return new Frame(px, f.w, f.h, f.srcW, f.srcH, f.x0, f.y0);
    }

    static long noise = 1;

    static Frame flat(int argb) {
        int[] px = new int[400 * 260];
        java.util.Arrays.fill(px, argb);
        return new Frame(px, 400, 260, 1612, 720, 0, 0);
    }

    /** 菜单：没有箭头，但有自己的花纹 */
    static Frame menu(int seed) {
        java.util.Random r = new java.util.Random(seed);
        int[] px = new int[400 * 260];
        for (int y = 0; y < 260; y++) for (int x = 0; x < 400; x++) {
            int v = (x / 40 + y / 26 + seed) % 2 == 0 ? 210 : 120 + r.nextInt(8);
            px[y * 400 + x] = 0xFF000000 | v << 16 | v << 8 | v;
        }
        return new Frame(px, 400, 260, 1612, 720, 0, 0);
    }

    public static void run() {
        SelfTest.section("飞行：金色农田 / 快速移动 / 开关菜单 / 箭头被遮");
        final Plane w = MapnavTests.world(77, 1400, 1400);
        final BaseMap map = new BaseMap("fly", w, 1.0, 0, 0, 1);
        final UMap um = UMap.build(MapPack.to8(w), 1400, 1.0);
        MapnavTests.Opt o = new MapnavTests.Opt();
        o.icons = 3;
        o.noise = 0;

        check(MiniPresence.present(farm(MapnavTests.render(w, 500, 500, o), true), G), "金黄农田上空：认得出小地图还在");
        check(!MiniPresence.present(farm(MapnavTests.render(w, 500, 500, o), false), G), "金黄农田但没有箭头：不算");
        check(!MiniPresence.present(flat(0xFFFAD57D), G) && !MiniPresence.present(flat(0xFFBCA062), G), "整片亮金 / 整片土黄的界面：不算小地图");
        check(!MiniPresence.present(menu(1), G), "灰白菜单：不算小地图");

        // 合成地形的纹理比真实地图少得多，下面的比例只是「别退化」的护栏，不代表实机准确率
        // （实机用 tools/mapnav-replay/VideoReplay 拿实录回放：1~5 倍速、一秒一帧，定位 97%~100%）。
        // 先是没有图标的干净画面，再是带 3 个固定在小地图上的图标：固定图标在低对比度的合成地形上会让里程计误认为没动，已知偏弱。
        for (int variant = 0; variant < 2; variant++) {
            MapnavTests.Opt ov = new MapnavTests.Opt();
            ov.icons = variant == 0 ? 0 : 3;
            ov.noise = 0;
            final double need = variant == 0 ? 0.60 : 0.40;
            for (int sp : new int[]{10, 20, 30, 40}) {
                MapTracker t = new MapTracker(map, um, G);
                double x = 140, y = 160, a = 0.55;
                t.seed(x, y, 0);
                int ok = 0, n = 0; double worst = 0;
                for (int i = 0; i < 60; i++) {
                    double v = Math.min(sp, 4 + i * 5);                  // 起飞加速
                    if (x > 1240 || x < 130) a = Math.PI - a;
                    if (y > 1240 || y < 130) a = -a;
                    x += Math.cos(a) * v; y += Math.sin(a) * v;
                    a += 0.05 * Math.sin(i * 0.4);
                    Fix f = t.update(farm(MapnavTests.render(w, x, y, ov), true), 1000L + i * 1000L);   // 手机上约 1 秒认一帧
                    n++;
                    if (f.state == Fix.State.TRACKING) { double e = Math.hypot(f.x - x, f.y - y); if (e < 3) ok++; else worst = Math.max(worst, e); }
                }
                check(ok >= need * n, String.format("%s、每秒 %du（约 %.0f 米/秒）、一秒一帧：%d/%d 帧跟住（要求 ≥ %.0f%%），报错位时最大误差 %.1fu",
                        variant == 0 ? "无图标" : "3 个固定图标", sp, sp * 0.836, ok, n, need * 100, worst));
            }
        }

        MapTracker t = new MapTracker(map, um, G);
        t.seed(700, 640, 0);
        long now = 1000;
        for (int i = 0; i < 5; i++, now += 500) t.update(farm(MapnavTests.render(w, 700 + i * 4, 640, o), true), now);
        // 箭头被图标盖住几帧、人还在走
        boolean kept = true;
        for (int i = 5; i < 10; i++, now += 500) kept &= t.update(farm(MapnavTests.render(w, 700 + i * 4, 640, o), false), now).state == Fix.State.TRACKING;
        check(kept, "箭头认不出、但画面接得上：继续跟踪");
        boolean rej = true;
        for (int i = 0; i < 20; i++, now += 500) rej &= t.update(menu(i / 5), now).state != Fix.State.TRACKING;
        check(rej && t.offScreen(), "打开菜单：不报位置");
        Fix back = t.update(farm(MapnavTests.render(w, 738, 641, o), true), now);
        check(back.state == Fix.State.TRACKING && Math.hypot(back.x - 738, back.y - 641) < 3, "关掉菜单第一帧就接回原处");
        for (int i = 0; i < 12; i++, now += 500) t.update(menu(i), now);
        back = t.update(farm(MapnavTests.render(w, 240, 1100, o), true), now);
        check(back.state != Fix.State.TRACKING || Math.hypot(back.x - 240, back.y - 1100) < 3, "菜单期间传送走了：不会错认成还在原处");
    }
}
