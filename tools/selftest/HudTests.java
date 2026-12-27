import com.azp.defog.overlay.HudData;
import com.azp.defog.overlay.HudGeometry;
import com.azp.defog.stamina.Stamina;
import com.azp.defog.stamina.StaminaState;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.SceneBank;
import com.azp.defog.vision.SceneGrid;

import java.util.Calendar;
import java.util.Random;
import java.util.TimeZone;

/**
 * 1.3.0016：游戏内浮窗的自检（纯 Java 部分）：几何、不碰 HUD / 识别区、体力页的字、界面识别的屏蔽区。
 * 窗口、绘制、手势这些 Android 侧的东西只能在真机上看，见 docs/浮窗设计.md 末尾的检查点。
 */
public class HudTests {

    static void check(boolean ok, String what) { SelfTest.check(ok, what); }
    static void section(String s) { SelfTest.section(s); }

    static boolean near(float a, float b, float eps) { return Math.abs(a - b) <= eps; }

    // ------------------------------------------------------------ 几何

    static void geometryNumbers() {
        section("HudGeometry：1612×720 上的数字和设计书一致");
        float[][] band = {{523, 658}, {545, 636}, {567, 614}};
        float[][] pan = {{92, 276}, {110, 340}, {128, 404}};
        for (int i = 0; i < 3; i++) {
            HudGeometry g = new HudGeometry(1612, 720, i);
            String nm = HudGeometry.SCALE_NAMES[i];
            check(near(g.centerMin, band[i][0], 0.5f) && near(g.centerMax, band[i][1], 0.5f),
                    nm + "档：圆心可拖动范围 " + band[i][0] + "–" + band[i][1] + "u（" + g.centerMin + "–" + g.centerMax + "）");
            float[] p = g.panelRect(g.centerMin);
            check(near(p[1], pan[i][0], 0.5f) && near(p[3], pan[i][1], 0.5f),
                    nm + "档：面板顶 / 底 " + pan[i][0] + " / " + pan[i][1] + "u（" + p[1] + " / " + p[3] + "）");
        }
        HudGeometry g = new HudGeometry(1612, 720, 0);
        float[] b = g.buttonRect(560);
        check(near(b[1], 16, 0.01f) && near(b[3], 88, 0.01f) && near(b[2] - b[0], 72, 0.01f), "按钮窗口 72×72u，顶距上缘 16u");
        float[] v = g.buttonVisible(560);
        check(near(v[2] - v[0], 52, 0.01f) && near((v[1] + v[3]) / 2, 52, 0.01f), "按钮可见直径 52u，圆心 y=52u");
        float[] pn = g.panelRect(560);
        check(near(pn[2] - pn[0], 176, 0.01f) && near(pn[3] - pn[1], 184, 0.01f), "面板 176×184u");
        check(near(g.centerX(g.defaultT()), 560, 0.5f), "默认圆心 560u");
        check(near(g.tOf(g.centerX(0.37f)), 0.37f, 0.001f), "位置比例 ↔ 圆心 x 来回换算一致");
        check(near(g.centerX(-1), g.centerMin, 0.01f) && near(g.centerX(2), g.centerMax, 0.01f), "比例越界夹回范围内");
        check(near(g.clampCenter(0), g.centerMin, 0.01f) && near(g.clampCenter(9999), g.centerMax, 0.01f), "拖到范围外：夹住");

        HudGeometry h = new HudGeometry(2400, 1080, 0);
        check(near(h.u, 1.5f, 1e-4f) && near(h.centerMin, 523 * 1.5f, 0.5f), "屏幕放大 1.5 倍（2400×1080）：u=1.5，范围等比例放大");
        check(HudGeometry.usable(1612, 720) && HudGeometry.usable(2400, 1080), "横屏可用");
        check(!HudGeometry.usable(720, 1612) && !HudGeometry.usable(1000, 800), "竖屏 / 接近方形不显示浮窗");
        HudGeometry narrow = new HudGeometry(1280, 720, 0);
        check(near(narrow.centerMin, narrow.centerMax, 0.01f) && narrow.defaultT() == 0f, "16:9 窄屏：范围缩成一个点");
    }

    static void noHudCollision() {
        section("不碰 HUD、不进识别区：各种屏幕 × 三档尺寸 × 各个位置 × 收起 / 展开");
        int[][] sizes = {{1280, 720}, {1440, 720}, {1560, 720}, {1612, 720}, {1728, 720}, {1920, 1080}, {2400, 1080}, {2592, 1080}, {3200, 1440}};
        float[] ts = {0f, 0.25f, 0.5f, 0.75f, 1f};
        int hardBad = 0, softBad = 0, total = 0, softTotal = 0;
        StringBuilder softWhere = new StringBuilder();
        for (int[] s : sizes) {
            for (int sc = 0; sc < HudGeometry.SCALES.length; sc++) {
                HudGeometry g = new HudGeometry(s[0], s[1], sc);
                for (float t : ts) {
                    float cx = g.centerX(t);
                    for (int open = 0; open < 2; open++) {
                        total++;
                        String[] hh = g.hits(cx, open == 1, true);
                        if (hh.length > 0) {
                            hardBad++;
                            System.out.println("    压到硬区域：" + s[0] + "×" + s[1] + " 档" + sc + " t=" + t + " " + (open == 1 ? "展开" : "收起") + " → " + java.util.Arrays.toString(hh));
                        }
                        // 主角（常态站姿）：标准档任何屏幕都不遮；大 / 特大档只要面板在左右还有拖动余地就不遮，
                        // 窄屏上范围缩成一个点（放不下了）才可能压到主角头顶，那是已知限制
                        softTotal++;
                        String[] all = g.hits(cx, open == 1, false);
                        if (all.length > hh.length) {
                            if (sc == 0 || g.centerMax > g.centerMin) {
                                softBad++;
                                System.out.println("    压到主角：" + s[0] + "×" + s[1] + " 档" + sc + " t=" + t + " " + (open == 1 ? "展开" : "收起") + " → " + java.util.Arrays.toString(all));
                            }
                            else if (softWhere.indexOf(s[0] + "×" + s[1] + " 档" + sc) < 0) softWhere.append(s[0]).append("×").append(s[1]).append(" 档").append(sc).append("；");
                        }
                    }
                }
            }
        }
        check(hardBad == 0, "硬区域（小地图 / 任务栏 / 右上菜单 / 体力识别条 / 队员 / 技能 / 移动 / 血条）一次都没压到（" + total + " 种组合）");
        check(softBad == 0, "主角（常态）：标准档在所有屏幕上都不遮；大 / 特大档只要还有拖动余地就不遮");
        System.out.println("    已知限制（窄屏 + 大 / 特大档，可拖动范围缩成一个点，面板可能压到主角头顶）：" + (softWhere.length() == 0 ? "无" : softWhere));
        HudGeometry g = new HudGeometry(1612, 720, 0);
        float[] roi = null;
        for (HudGeometry.Zone z : HudGeometry.ZONES) if (z.name.startsWith("体力识别条")) roi = z.rect(1612, 720);
        check(roi != null && near(roi[0], 1128.4f, 0.5f) && near(roi[3], 108f, 0.5f), "体力识别条 ROI = 右 30% × 上 15%（x≥1128，y≤108）");
        check(!HudGeometry.intersects(g.panelRect(g.centerMax), roi) && !HudGeometry.intersects(g.buttonRect(g.centerMax), roi),
                "最右位置的按钮 / 面板也离体力识别条很远");
    }

    static void occupied() {
        section("占用区域（给界面识别做屏蔽区）");
        HudGeometry g = new HudGeometry(1612, 720, 0);
        float[][] one = g.occupiedFractions(560, false);
        float[][] two = g.occupiedFractions(560, true);
        check(one.length == 1 && two.length == 2, "收起 1 块、展开 2 块");
        boolean in01 = true;
        for (float[][] set : new float[][][]{one, two}) for (float[] r : set) for (float x : r) if (x < 0 || x > 1) in01 = false;
        check(in01, "全部是 0..1 的比例");
        boolean[] m = SceneGrid.maskOf(two);
        int n = 0;
        for (boolean b : m) if (b) n++;
        check(n > 40 && n < 100, "展开时盖住 " + n + " 格（共 " + SceneGrid.N + "，约 " + Math.round(100.0 * n / SceneGrid.N) + "%）");
        check(SceneGrid.maskOf(null) == null && SceneGrid.maskOf(new float[0][]) == null, "没有浮窗：不屏蔽");
        boolean[] all = SceneGrid.maskOf(new float[][]{{0, 0, 1, 1}});
        int na = 0;
        for (boolean b : all) if (b) na++;
        check(na == SceneGrid.N, "整屏矩形：全部格子被屏蔽");
    }

    // ------------------------------------------------------------ 体力页的字

    static long utc(int y, int mo, int d, int h, int mi) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.clear();
        c.set(y, mo - 1, d, h, mi, 0);
        return c.getTimeInMillis();
    }

    static StaminaState[] states(int primordial, long time, boolean phase, boolean trusted, long seen, int key, int hex) {
        StaminaState[] st = new StaminaState[Stamina.COUNT];
        for (int i = 0; i < st.length; i++) st[i] = new StaminaState(i);
        st[0].value = primordial; st[0].time = time; st[0].phase = phase; st[0].trusted = trusted; st[0].seen = seen;
        if (key >= 0) { st[1].value = key; st[1].time = time; st[1].trusted = true; }
        if (hex >= 0) { st[2].value = hex; st[2].time = time; st[2].trusted = true; }
        return st;
    }

    static void data() {
        section("HudData：体力页的字");
        TimeZone utc = TimeZone.getTimeZone("UTC");
        long now = utc(2026, 12, 12, 12, 0);

        HudData none = HudData.of(states(0, 0, false, false, 0, -1, -1), now, utc);
        check(!none.known && none.big.equals("?") && none.dot == HudData.DOT_NONE && none.keyText.equals("--") && none.hexText.equals("--"),
                "没有读数：按钮显示「?」、状态点灰、周常 --");
        check(HudData.of(null, now, utc).big.equals("?"), "状态数组为空也不崩");

        // 10 分钟前读到 117（恢复点已校准），30 秒前刚读过一次
        HudData d = HudData.of(states(117, now - 600000, true, true, now - 30000, 7, 5), now, utc);
        check(d.known && d.cur == 118 && d.big.equals("118") && d.capText.equals("/300"), "读数 117 过了 10 分钟：当前 118（" + d.big + "）");
        check(d.nextText.equals("2:00"), "下一点 2:00（" + d.nextText + "）");
        check(d.dot == HudData.DOT_FRESH, "30 秒前读到过：状态点绿");
        check(d.fullText.startsWith("明 "), "回满在明天（" + d.fullText + "）");
        check(d.keyText.equals("7") && d.hexText.equals("5"), "晶钥 7、异辉 5");
        check(near(d.frac, 118f / 300f, 1e-4f), "进度条 118/300");

        HudData e = HudData.of(states(117, now - 600000, false, true, now - 30000, -1, -1), now, utc);
        check(e.nextText.equals("≤2:00") || e.nextText.startsWith("≤"), "恢复点还没校准：倒计时前面加「≤」（" + e.nextText + "）");

        HudData old = HudData.of(states(117, now - 600000, true, true, now - 5 * 60000, -1, -1), now, utc);
        check(old.dot == HudData.DOT_ESTIMATE, "5 分钟前读到的：状态点黄（靠推算）");
        HudData unsure = HudData.of(states(117, now - 20000, true, false, now - 10000, -1, -1), now, utc);
        check(unsure.dot == HudData.DOT_ESTIMATE, "待确认的读数：状态点黄");
        HudData restart = HudData.of(states(117, now - 20000, true, true, 0, -1, -1), now, utc);
        check(restart.dot == HudData.DOT_ESTIMATE, "刚重启（内存里没有读数时间）：状态点黄");

        HudData full = HudData.of(states(300, now - 100000, true, true, now - 1000, -1, -1), now, utc);
        check(full.big.equals("300") && full.nextText.equals("已满") && full.fullText.equals("已满") && near(full.frac, 1f, 1e-4f), "满 300：已满");
        HudData over = HudData.of(states(320, now - 100000, true, false, now - 1000, -1, -1), now, utc);
        check(over.big.equals("320") && over.nextText.equals("已满") && near(over.frac, 1f, 1e-4f), "超上限 320：数字照实显示，进度条满，已满");

        // 回满时刻的写法
        check(HudData.clock(utc(2026, 12, 12, 21, 15), now, utc).equals("今 21:15"), "同一天：今 21:15");
        check(HudData.clock(utc(2026, 12, 13, 6, 42), now, utc).equals("明 06:42"), "第二天：明 06:42");
        check(HudData.clock(utc(2026, 12, 14, 6, 42), now, utc).equals("12/14 06:42"), "再往后：12/14 06:42");
        check(HudData.clock(utc(2027, 1, 1, 6, 0), utc(2026, 12, 31, 20, 0), utc).equals("明 06:00"), "跨年：12/31 晚上看 1/1 早上 = 明");
        check(HudData.clock(utc(2026, 3, 1, 1, 0), utc(2026, 2, 28, 23, 0), utc).equals("明 01:00"), "跨月：2/28 晚上看 3/1 凌晨 = 明");
        TimeZone sh = TimeZone.getTimeZone("Asia/Shanghai");
        check(HudData.clock(utc(2026, 12, 12, 17, 0), utc(2026, 12, 12, 12, 0), sh).equals("明 01:00"), "时区：UTC 17:00 在上海是第二天 01:00（明）");

        HudData d2 = HudData.of(states(117, now - 600000, true, true, now - 30000, 7, 5), now, utc);
        check(d.sameAs(d2) && !d.sameAs(e) && !d.sameAs(null), "sameAs：显示内容一样才算一样");
    }

    // ------------------------------------------------------------ 界面识别：浮窗屏蔽区

    static void sceneMask() {
        section("界面识别：浮窗盖住的格子被屏蔽后，照样认得出界面");
        Random rnd = new Random(23);
        SceneBank b = SceneTests.bank();
        SceneTests.addPages(b, "entry", 0, 3, rnd, true);
        SceneTests.addPages(b, "form", 1, 3, rnd, true);
        SceneTests.addPages(b, "result", 2, 3, rnd, true);
        int asp = SceneGrid.aspect(1612, 720);
        HudGeometry g = new HudGeometry(1612, 720, 0);
        float[][] rects = g.occupiedFractions(560, true);
        boolean[] mask = SceneGrid.maskOf(rects);

        int okMasked = 0, okPlain = 0, tt = 0;
        String[] ids = {"entry", "form", "result"};
        for (int kind = 0; kind < 3; kind++) {
            for (int rep = 0; rep < 10; rep++) {
                Frame f = SceneTests.page(kind, rnd, 403, 180);
                // 把浮窗画进画面：面板是深色块，按钮是金色块（颜色和界面里的固定元素都不一样）
                SceneTests.fill(f.px, 403, 180, rects[1][0], rects[1][1], rects[1][2] - rects[1][0], rects[1][3] - rects[1][1], 0xFF0A1325);
                SceneTests.fill(f.px, 403, 180, rects[0][0], rects[0][1], rects[0][2] - rects[0][0], rects[0][3] - rects[0][1], 0xFFFFC95E);
                byte[] cells = SceneGrid.cells(f);
                tt++;
                SceneBank.Match mm = b.match(cells, asp, mask);
                if (mm != null && mm.id.equals(ids[kind])) okMasked++;
                SceneBank.Match mp = b.match(cells, asp);
                if (mp != null && mp.id.equals(ids[kind])) okPlain++;
            }
        }
        check(okMasked == tt, "带浮窗的画面 + 屏蔽区：30/30 认对（" + okMasked + "/" + tt + "）");
        System.out.println("    对照：同样的画面不用屏蔽区 " + okPlain + "/" + tt + "（浮窗只占 " + Math.round(100.0 * count(mask) / SceneGrid.N) + "% 的格子，本来影响就不大）");

        // 浮窗盖得太多（超过 30% 的固定点）：不下结论，宁可认不出
        Frame f = SceneTests.page(0, rnd, 403, 180);
        float[][] huge = {{0f, 0f, 0.7f, 1f}};
        check(b.match(SceneGrid.cells(f), asp, SceneGrid.maskOf(huge)) == null, "盖住 70% 的屏幕：不下结论（返回 null），不会瞎认");
        // 没有屏蔽区和有一个空屏蔽区结果一样
        check(b.match(SceneGrid.cells(f), asp, null) != null && b.match(SceneGrid.cells(f), asp) != null, "不带屏蔽区的老接口行为不变");
    }

    static int count(boolean[] m) {
        int n = 0;
        for (boolean x : m) if (x) n++;
        return n;
    }

    public static void run() {
        geometryNumbers();
        noHudCollision();
        occupied();
        data();
        sceneMask();
    }
}
