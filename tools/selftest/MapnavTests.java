import com.azp.defog.mapnav.BaseMap;
import com.azp.defog.mapnav.Fix;
import com.azp.defog.mapnav.LocationStore;
import com.azp.defog.mapnav.Locator;
import com.azp.defog.mapnav.MapLocateTask;
import com.azp.defog.mapnav.MiniMapGeometry;
import com.azp.defog.mapnav.Plane;
import com.azp.defog.mapnav.Template;
import com.azp.defog.mapnav.Zncc;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.Outcome;
import com.azp.defog.vision.Pacer;
import com.azp.defog.vision.Roi;

import java.util.Random;

/**
 * 小地图定位核心的自检（纯 Java）。
 *
 * 用「合成的世界 + 合成的小地图」验证算法本身：定位精度、跟踪、传送找回、图标 / 视野扇形 / 亮度变化下的稳健性、
 * 分辨率无关、认不出时不乱报。合成画面的构造参照真实实录里观察到的样子（正北朝上、圆盘渐隐、中心箭头、
 * 视野扇形、盖在地形上的彩色 / 白色图标、边缘被贴边的图标）。
 *
 * 不覆盖：真实底图上的命中率和阈值（要拿到底图后用 tools/mapnav-replay 回放实录）。
 */
public class MapnavTests {

    static void check(boolean ok, String what) { SelfTest.check(ok, what); }
    static void section(String s) { SelfTest.section(s); }

    // ------------------------------------------------------------ 合成世界

    /** 随机地形：多尺度高斯块 + 几条「路」+ 几条「河」。亮度 0~255 */
    static Plane world(long seed, int w, int h) {
        Random r = new Random(seed);
        float[] v = new float[w * h];
        java.util.Arrays.fill(v, 110f);
        for (int i = 0; i < w * h / 1500; i++) {
            double cx = r.nextDouble() * w, cy = r.nextDouble() * h;
            double rad = Math.exp(Math.log(3) + r.nextDouble() * (Math.log(70) - Math.log(3)));     // 3~70 像素，对数均匀：既有大块也有细节
            double amp = (r.nextDouble() - 0.5) * 70;
            int x0 = Math.max(0, (int) (cx - 2.5 * rad)), x1 = Math.min(w - 1, (int) (cx + 2.5 * rad));
            int y0 = Math.max(0, (int) (cy - 2.5 * rad)), y1 = Math.min(h - 1, (int) (cy + 2.5 * rad));
            for (int y = y0; y <= y1; y++)
                for (int x = x0; x <= x1; x++) {
                    double d2 = ((x - cx) * (x - cx) + (y - cy) * (y - cy)) / (rad * rad);
                    v[y * w + x] += (float) (amp * Math.exp(-d2));
                }
        }
        for (int k = 0; k < 60; k++) {            // 路和河：沿随机折线画 4~7 像素宽的带
            double x = r.nextDouble() * w, y = r.nextDouble() * h, ang = r.nextDouble() * Math.PI * 2;
            float delta = k % 2 == 0 ? 55f : -45f;
            int wid = 2 + r.nextInt(2);
            for (int s = 0; s < 500; s++) {
                ang += (r.nextDouble() - 0.5) * 0.18;
                x += Math.cos(ang) * 2; y += Math.sin(ang) * 2;
                for (int j = -wid; j <= wid; j++) for (int i = -wid; i <= wid; i++) {
                    int xx = (int) x + i, yy = (int) y + j;
                    if (xx >= 0 && yy >= 0 && xx < w && yy < h && i * i + j * j <= wid * wid) v[yy * w + xx] = 110f + delta + (float) (r.nextDouble() * 4);
                }
            }
        }
        for (int i = 0; i < v.length; i++) v[i] = Math.max(0, Math.min(255, v[i]));
        return new Plane(w, h, v);
    }

    /** 只有大块缓变明暗的地形（没有细节、路和岸线） */
    static Plane smoothWorld(long seed, int w, int h) {
        Random r = new Random(seed);
        float[] v = new float[w * h];
        java.util.Arrays.fill(v, 110f);
        for (int i = 0; i < w * h / 1800; i++) {
            double cx = r.nextDouble() * w, cy = r.nextDouble() * h, rad = 10 + r.nextDouble() * 70, amp = (r.nextDouble() - 0.5) * 90;
            for (int y = Math.max(0, (int) (cy - 2.5 * rad)); y <= Math.min(h - 1, (int) (cy + 2.5 * rad)); y++)
                for (int x = Math.max(0, (int) (cx - 2.5 * rad)); x <= Math.min(w - 1, (int) (cx + 2.5 * rad)); x++)
                    v[y * w + x] += (float) (amp * Math.exp(-(((x - cx) * (x - cx) + (y - cy) * (y - cy)) / (rad * rad))));
        }
        for (int i = 0; i < v.length; i++) v[i] = Math.max(0, Math.min(255, v[i]));
        return new Plane(w, h, v);
    }

    static double bilinear(Plane p, double x, double y) {
        x = Math.max(0, Math.min(p.w - 1.001, x)); y = Math.max(0, Math.min(p.h - 1.001, y));
        int x0 = (int) x, y0 = (int) y;
        double fx = x - x0, fy = y - y0;
        return (1 - fy) * ((1 - fx) * p.get(x0, y0) + fx * p.get(x0 + 1, y0)) + fy * ((1 - fx) * p.get(x0, y0 + 1) + fx * p.get(x0 + 1, y0 + 1));
    }

    static final class Opt {
        int W = 1612, H = 720;
        double scale = 1.0;       // 底图像素 / u
        int icons = 0;            // 盖在圆盘上的彩色图标数
        int whites = 0;           // 白色图标数
        boolean cone = true;
        double bright = 0;        // 整体亮度偏移（日夜）
        double noise = 2.5;
        long seed = 1;
    }

    static int rgb(double lum, double bright) {
        int R = clamp(0.75 * lum + bright), G = clamp(0.95 * lum + bright), B = clamp(0.70 * lum + bright);
        return 0xFF000000 | R << 16 | G << 8 | B;
    }

    static int clamp(double v) { return (int) Math.max(0, Math.min(255, Math.round(v))); }

    /** 在世界 (wx, wy)（底图像素，可带小数）处渲染一帧小地图画面 */
    static Frame render(Plane world, double wx, double wy, Opt o) {
        MiniMapGeometry g = MiniMapGeometry.DEFAULT;
        double u = o.H / 720.0;
        int[] px = new int[o.W * o.H];
        Random r = new Random(o.seed);
        double cxs = g.cx * u, cys = g.cy * u;
        for (int Y = 0; Y < o.H; Y++) {
            for (int X = 0; X < o.W; X++) {
                double dx = (X - cxs) / u, dy = (Y - cys) / u, d = Math.hypot(dx, dy);
                // 背景：游戏场景（随便一个缓变的蓝灰色 + 噪声）
                double bg = 90 + 40 * Math.sin(X * 0.01) * Math.cos(Y * 0.013) + r.nextDouble() * 6;
                int c = 0xFF000000 | clamp(bg * 0.6) << 16 | clamp(bg * 0.8) << 8 | clamp(bg + 40);
                if (d <= 70) {
                    double lum = bilinear(world, wx + dx * o.scale, wy + dy * o.scale);
                    lum += r.nextGaussian() * o.noise;
                    int map = rgb(lum, o.bright);
                    double a = d <= 62 ? 1.0 : Math.max(0, (70 - d) / 8.0);     // 62u 以外渐隐
                    c = blend(c, map, a);
                }
                px[Y * o.W + X] = c;
            }
        }
        // 视野扇形：从圆心往上的一个楔形，整体提亮
        if (o.cone) {
            for (int Y = 0; Y < o.H; Y++) for (int X = 0; X < o.W; X++) {
                double dx = (X - cxs) / u, dy = (Y - cys) / u, d = Math.hypot(dx, dy);
                if (d < 12 || d > 36 || dy > -0.2 * d) continue;
                double ang = Math.atan2(dx, -dy);
                if (Math.abs(ang) < 0.5) px[Y * o.W + X] = blend(px[Y * o.W + X], 0xFFFFFFFF, 0.30);
            }
        }
        for (int i = 0; i < o.icons; i++) disc(px, o, cxs + (r.nextDouble() - 0.5) * 100 * u, cys + (r.nextDouble() - 0.5) * 100 * u,
                6 * u, i % 2 == 0 ? 0xFFDC2828 : 0xFFF0C83C, g, u);
        for (int i = 0; i < o.whites; i++) disc(px, o, cxs + (r.nextDouble() - 0.5) * 100 * u, cys + (r.nextDouble() - 0.5) * 100 * u,
                5 * u, 0xFFFAFAFA, g, u);
        disc(px, o, cxs, cys, 9 * u, 0xFFF5C842, g, u);     // 玩家箭头（金色）盖在最上面
        return Frame.whole(px, o.W, o.H);
    }

    static void disc(int[] px, Opt o, double cx, double cy, double rad, int color, MiniMapGeometry g, double u) {
        for (int Y = (int) (cy - rad) - 1; Y <= cy + rad + 1; Y++) for (int X = (int) (cx - rad) - 1; X <= cx + rad + 1; X++) {
            if (X < 0 || Y < 0 || X >= o.W || Y >= o.H) continue;
            if (Math.hypot(X - cx, Y - cy) <= rad) px[Y * o.W + X] = color;
        }
    }

    static int blend(int a, int b, double t) {
        int r = (int) Math.round(((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = (int) Math.round(((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = (int) Math.round((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    static BaseMap map(Plane w) { return new BaseMap("synthetic", w, 1.0, 0, 0, 1); }

    static double err(Fix f, double x, double y) {
        return f.hasPosition() ? Math.hypot(f.x - x, f.y - y) : 1e9;
    }

    // ------------------------------------------------------------ 用例

    public static void run() {
        Plane w = world(7, 1400, 1000);
        BaseMap bm = map(w);
        MiniMapGeometry g = MiniMapGeometry.DEFAULT;

        section("定位核心：合成世界的纹理和实录相当");
        {
            Opt o = new Opt(); o.noise = 0; o.cone = false;
            Template t = Template.build(new Template.Source(render(w, 600, 500, o), MiniMapGeometry.HP_U), g, 1.0);
            check(t != null && t.sigma > 9 && t.sigma < 22, "高通后的纹理强度落在实录范围内（实录 8.9~19.5，这里 " + (t == null ? -1 : String.format("%.1f", t.sigma)) + "）");
        }

        section("定位核心：匹配基础");
        {
            Opt o = new Opt(); o.noise = 0; o.cone = false;
            Frame f = render(w, 600, 500, o);
            Template t = Template.build(new Template.Source(f), g, 1.0);
            check(t != null && t.n > 6000, "720 高的画面上圆盘模板点数合理（≈ π·58² − π·11² ≈ 10200），n=" + (t == null ? -1 : t.n));
            double s = t == null ? -9 : Zncc.score(w, t, 600, 500);
            check(s > 0.99, "无噪声、无图标时在真实位置得分≈1，得 " + s);
            double s2 = t == null ? -9 : Zncc.score(w, t, 612, 500);
            check(s2 < s - 0.2, "偏 12 像素得分明显下降（" + s2 + " < " + s + "）");
            Opt o15 = new Opt(); o15.W = 2416; o15.H = 1080; o15.noise = 0; o15.cone = false;
            Template t15 = Template.build(new Template.Source(render(w, 600, 500, o15)), g, 1.0);
            check(t15 != null && Math.abs(t15.n - t.n) < t.n * 0.05, "1080 高的画面模板点数和 720 高的相差 5% 以内：" + (t15 == null ? -1 : t15.n) + " vs " + t.n);
        }

        section("定位核心：全图定位精度");
        {
            Random r = new Random(11);
            int good = 0, wrong = 0, total = 30;
            double worst = 0;
            for (int i = 0; i < total; i++) {
                double x = 120 + r.nextDouble() * (w.w - 240), y = 120 + r.nextDouble() * (w.h - 240);
                Opt o = new Opt(); o.seed = 100 + i; o.icons = 4; o.whites = 3; o.bright = (i % 2 == 0) ? 0 : 14;
                Locator loc = new Locator(bm, g);
                Fix fx = loc.update(render(w, x, y, o), 1000);
                if (fx.state == Fix.State.TRACKING) {
                    double e = err(fx, x, y);
                    if (e <= 1.0 && fx.global) good++; else wrong++;
                    worst = Math.max(worst, e);
                }
            }
            // 优先保证「报出来的一定对」（误报会把覆盖记录画到错的地方），其次才是尽量多找到
            check(wrong == 0, "30 个随机位置（带图标、亮度差、视野扇形）：报出来的位置没有一个错的（误差都 ≤ 1 像素，最差 " + String.format("%.2f", worst) + "）");
            check(good >= 24, "其中至少 24 个能全图定位成功（其余是纹理 / 唯一性不够，宁可不报）：" + good + "/" + total);
        }
        {
            Opt o = new Opt(); o.W = 2416; o.H = 1080;
            Locator loc = new Locator(bm, g);
            Fix fx = loc.update(render(w, 700.3, 400.6, o), 1000);
            check(fx.state == Fix.State.TRACKING && err(fx, 700.3, 400.6) <= 1.0, "1080 高的画面（u=1.5）定位到同一位置，误差 " + String.format("%.2f", err(fx, 700.3, 400.6)));
        }
        {
            Opt o = new Opt(); o.noise = 1.0;
            Locator loc = new Locator(bm, g);
            Fix fx = loc.update(render(w, 500.5, 450.5, o), 1000);
            check(err(fx, 500.5, 450.5) <= 0.35, "半像素位置的亚像素精度 ≤ 0.35：" + String.format("%.2f", err(fx, 500.5, 450.5)));
        }

        section("定位核心：跟踪 / 传送找回");
        {
            Locator loc = new Locator(bm, g);
            double x = 300, y = 300;
            int locals = 0, bad = 0;
            double worst = 0;
            for (int i = 0; i < 60; i++) {
                x += 3.0; y += 1.5;                                    // 约 3.4 像素/帧
                Opt o = new Opt(); o.seed = 500 + i; o.icons = 3; o.whites = 2;
                Fix fx = loc.update(render(w, x, y, o), 1000 + i * 250L);
                if (fx.state != Fix.State.TRACKING || err(fx, x, y) > 1.2) bad++;
                if (i > 0 && !fx.global) locals++;
                worst = Math.max(worst, err(fx, x, y));
            }
            check(bad == 0, "沿直线走 60 帧全部 TRACKING 且误差 ≤ 1.2，不合格 " + bad + " 帧，最差 " + String.format("%.2f", worst));
            check(locals >= 58, "首帧之后都走局部跟踪（不重复全图搜索）：" + locals + "/59");

            // 传送：一下子跳 600 像素
            double nx = x + 600, ny = y + 300;       // 往右下跳 670 像素（仍在世界范围内）
            long t = 1000 + 60 * 250L;
            Opt o = new Opt(); o.seed = 900;
            Fix f1 = loc.update(render(w, nx, ny, o), t);
            check(f1.state != Fix.State.TRACKING || err(f1, nx, ny) <= 1.2, "传送后第一帧不会报一个错的位置（要么找回要么丢）");
            Fix f2 = f1;
            for (int i = 1; i <= 8 && !(f2.state == Fix.State.TRACKING && err(f2, nx, ny) <= 1.2); i++) f2 = loc.update(render(w, nx, ny, o), t + i * 500L);
            check(f2.state == Fix.State.TRACKING && err(f2, nx, ny) <= 1.2 && f2.global, "传送后 4 秒内全图找回，误差 " + String.format("%.2f", err(f2, nx, ny)));
        }

        section("定位核心：认不出时不乱报");
        {
            Plane other = world(99, 1400, 1000);                       // 别的地图的小地图
            Locator loc = new Locator(bm, g);
            Opt o = new Opt();
            Fix fx = loc.update(render(other, 600, 500, o), 1000);
            check(fx.state == Fix.State.LOST && !fx.hasPosition(), "别的地图的画面：不接受任何位置（得分 " + fx.score + " 不够或次优太近）");
            Fix last = fx;
            for (int i = 1; i <= 8; i++) last = loc.update(render(other, 600, 500, o), 1000 + i * 1600L);
            check(last.state == Fix.State.LOST && Double.isNaN(last.worldX), "连续认不出 → LOST，世界坐标是 NaN（覆盖记录据此断开）");
        }
        {
            Plane flat = new Plane(1400, 1000);
            java.util.Arrays.fill(flat.v, 120f);
            Locator loc = new Locator(map(flat), g);
            Opt o = new Opt(); o.noise = 0; o.cone = false;
            Fix fx = loc.update(render(flat, 600, 500, o), 1000);
            check(fx.state == Fix.State.LOST && fx.note != null && fx.note.contains("纯色"), "纯色画面（没有纹理）不定位，说明原因：" + fx.note);
        }
        {
            Plane rep = world(5, 1400, 1000);
            for (int y = 0; y < 1000; y++) for (int x = 700; x < 1400; x++) rep.v[y * 1400 + x] = rep.v[y * 1400 + x - 700];   // 右半边是左半边的复制
            Locator loc = new Locator(map(rep), g);
            Opt o = new Opt(); o.noise = 1.0; o.cone = false;
            Fix fx = loc.update(render(rep, 300, 500, o), 1000);
            check(fx.state == Fix.State.LOST, "地图上有两处一模一样的地方：全图搜索次优得分太近，宁可不报（margin " + String.format("%.3f", fx.margin) + "）");
            loc.setHint(300, 500, 150);
            Fix hinted = loc.update(render(rep, 300, 500, o), 5000);
            check(hinted.state == Fix.State.TRACKING && err(hinted, 300, 500) <= 1.0, "给了『大概在这附近』的提示后只在附近找，唯一确定 → 定位成功");
        }

        section("定位核心：只有明暗渐变的画面不会被当成匹配（高通的回归用例）");
        {
            // 早期版本直接比亮度：两片都只有一个平缓渐变的地形，ZNCC 能高达 0.93，被当成「找到了」。高通之后纹理强度不够，不定位。
            Plane smoothA = smoothWorld(7, 1400, 1000), smoothB = smoothWorld(99, 1400, 1000);
            Opt o = new Opt(); o.noise = 1.0;
            Locator loc = new Locator(map(smoothA), g);
            Fix fx = loc.update(render(smoothB, 600, 500, o), 1000);
            check(fx.state == Fix.State.LOST, "平滑地形上别处的画面不报位置：" + fx);
        }

        section("定位核心：图标 / 视野扇形 / 日夜");
        {
            Opt o = new Opt(); o.icons = 9; o.whites = 5; o.bright = -18; o.seed = 4;
            Locator loc = new Locator(bm, g);
            Fix fx = loc.update(render(w, 800, 350, o), 1000);
            check(fx.state == Fix.State.TRACKING && err(fx, 800, 350) <= 1.5, "圆盘上盖了 14 个图标（约占 17%）、整体变暗：误差 " + String.format("%.2f", err(fx, 800, 350)) + "，完整得分 " + String.format("%.2f", fx.score) + "，截尾得分 " + String.format("%.2f", fx.scoreTrim) + (fx.note == null ? "" : "；" + fx.note));
            check(fx.scoreTrim > fx.score + 0.02, "截尾得分高于完整得分（图标被排除在外）");
        }

        section("定位任务：接进识别框架");
        {
            LocationStore store = new LocationStore();
            Locator loc = new Locator(bm, g);
            final boolean[] on = {false};
            MapLocateTask task = new MapLocateTask(loc, store, new Pacer(500, 500, 2000, 0.5, 5, 3), new MapLocateTask.Gate() {
                @Override public boolean active() { return on[0]; }
            });
            Opt o = new Opt();
            Frame whole = render(w, 650, 420, o);
            int[] rect = task.roi().rect(whole.w, whole.h);
            Frame crop = whole.crop(rect);
            check(crop != null && rect[0] == 0 && rect[1] == 0, "取帧范围从屏幕左上角开始，裁得出来");
            check(!task.gate(crop), "没人看（Gate 关）→ 不跑");
            on[0] = true;
            check(task.gate(crop), "有人看（Gate 开）→ 跑");
            Outcome out = task.run(crop, 1000);
            Fix fx = store.snapshot();
            check(out.hit && fx != null && fx.state == Fix.State.TRACKING && err(fx, 650, 420) <= 1.0, "裁出来的左上角一块上也能定位（Frame 的偏移处理正确）：" + (fx == null ? "无" : String.format("%.2f", err(fx, 650, 420))));
            check(store.trackingSince() == 1000, "LocationStore 记下连续跟踪的起点");
            // 15:9 的窄屏 / 21:9 的宽屏都要盖得住圆盘
            int[][] sizes = {{1280, 720}, {1680, 720}, {2416, 1080}};
            for (int[] s : sizes) {
                Opt os = new Opt(); os.W = s[0]; os.H = s[1];
                Frame wf = render(w, 650, 420, os);
                int[] rc = task.roi().rect(wf.w, wf.h);
                Template tt = Template.build(new Template.Source(wf.crop(rc)), g, 1.0);
                check(tt != null && tt.n > 6000, "屏幕 " + s[0] + "×" + s[1] + " 上取帧范围盖住整个圆盘（n=" + (tt == null ? -1 : tt.n) + "）");
            }
        }
    }
}
