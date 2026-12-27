import com.azp.defog.stamina.StaminaFlow;
import com.azp.defog.stamina.StaminaTask;
import com.azp.defog.stamina.StaminaTracker;
import com.azp.defog.vision.Cadence;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.Outcome;
import com.azp.defog.vision.Pacer;
import com.azp.defog.vision.RawScreencap;
import com.azp.defog.vision.Roi;
import com.azp.defog.vision.SceneBank;
import com.azp.defog.vision.SceneGrid;
import com.azp.defog.vision.SceneTask;
import com.azp.defog.vision.VisionHub;
import com.azp.defog.vision.VisionTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 1.3.0015：整屏缩略图取帧 / 界面识别 / 按界面切换节奏 的自检（纯 Java）。
 * 界面识别在真实截图上的准确率另有回归工具：tools/scene-regress。
 */
public class SceneTests {

    static void check(boolean ok, String what) { SelfTest.check(ok, what); }
    static void section(String s) { SelfTest.section(s); }

    // ------------------------------------------------------------ 缩略图取帧

    /** 合成一份 raw screencap 输出：12 字节头 + w×h×4，像素值是坐标的函数，方便核对 */
    static byte[] raw(int w, int h, int fmt, int header) {
        byte[] b = new byte[header + w * h * 4];
        put32(b, 0, w); put32(b, 4, h); put32(b, 8, fmt);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int o = header + (y * w + x) * 4;
                int r = (x * 7 + y) & 0xFF, g = (x + y * 3) & 0xFF, bl = (x * 5 + y * 11) & 0xFF;
                if (fmt == 5) { b[o] = (byte) bl; b[o + 1] = (byte) g; b[o + 2] = (byte) r; }
                else { b[o] = (byte) r; b[o + 1] = (byte) g; b[o + 2] = (byte) bl; }
                b[o + 3] = (byte) 0xFF;
            }
        }
        return b;
    }

    static void put32(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }

    static void thumbnails() {
        section("缩略图取帧：只抽样、三条路线逐点一致");
        int w = 1612, h = 720;
        byte[] b = raw(w, h, 1, 12);
        RawScreencap.Parsed p = RawScreencap.parse(b, b.length, new Roi[0], SceneGrid.SAMPLE_W);
        check(p.frame != null && p.frame.small != null, "只要缩略图：frame.small 有值（" + p.error + "）");
        Frame s = p.frame.small;
        int step = Frame.stepFor(w, SceneGrid.SAMPLE_W);
        check(step == 4 && s.w == 403 && s.h == 180 && s.srcW == w && s.srcH == h, "1612×720 → 步长 4，缩略图 403×180");
        check(p.frame.w == 0 && p.frame.px.length == 0 && p.frame.crop(Roi.topRight(0.3f, 0.15f)) == null,
                "没有原尺寸区域时 frame 本身是空的：crop 返回 null，不会误当整屏用");
        // 抽样点的值 = 整屏对应像素
        boolean same = true;
        for (int y = 0; y < s.h && same; y += 17) {
            for (int x = 0; x < s.w; x += 13) {
                int X = Frame.smallPos(x, step), Y = Frame.smallPos(y, step);
                int r = (X * 7 + Y) & 0xFF, g = (X + Y * 3) & 0xFF, bl = (X * 5 + Y * 11) & 0xFF;
                if (s.px[y * s.w + x] != (0xFF000000 | r << 16 | g << 8 | bl)) { same = false; break; }
            }
        }
        check(same, "缩略图每个点都等于整屏上对应的像素");
        check(2400 / Frame.stepFor(2400, 400) >= 395 && Frame.stepFor(2400, 400) == 6, "2400 宽的屏：步长 6");

        // 同时要原尺寸区域和缩略图
        Roi strip = Roi.topRight(0.30f, 0.15f);
        RawScreencap.Parsed p2 = RawScreencap.parse(b, b.length, new Roi[]{strip}, SceneGrid.SAMPLE_W);
        check(p2.frame != null && p2.frame.small != null && p2.frame.w == (int) (w * 0.30f) && p2.frame.crop(strip) != null,
                "同时要条带和缩略图：两个都在");
        check(java.util.Arrays.equals(p2.frame.small.px, s.px), "有没有原尺寸区域，缩略图都一样");

        // 老用法不变：不要缩略图，rois 为空 = 整屏
        RawScreencap.Parsed p3 = RawScreencap.parse(b, b.length, new Roi[0]);
        check(p3.frame != null && p3.frame.small == null && p3.frame.w == w && p3.frame.h == h, "老用法：不要缩略图，rois 为空仍是整屏");

        // 通道顺序（BGRA）、16 字节头
        byte[] b2 = raw(640, 288, 5, 16);
        RawScreencap.Parsed p4 = RawScreencap.parse(b2, b2.length, null, 400);
        check(p4.frame != null && p4.frame.small != null && p4.frame.small.w == 320, "BGRA + 16 字节头：缩略图宽 320（步长 2）");
        int X = Frame.smallPos(3, 2), Y = Frame.smallPos(5, 2);
        int r = (X * 7 + Y) & 0xFF, g = (X + Y * 3) & 0xFF, bl = (X * 5 + Y * 11) & 0xFF;
        check(p4.frame.small.px[5 * 320 + 3] == (0xFF000000 | r << 16 | g << 8 | bl), "BGRA 的红蓝没有互换");
        check(Frame.sampleWhole(whole(1612, 720), 1612, 720, 4).w == 403, "sampleWhole：和手机上各路线的取点规则相同");
    }

    static int[] whole(int w, int h) {
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) px[y * w + x] = 0xFF000000 | (x * 7 + y) & 0xFF;
        return px;
    }

    // ------------------------------------------------------------ 合成界面

    /** 一页「界面」：顶部标题条 + 底部按钮 + 一块大面板是固定的，中间一块是动态内容 */
    static Frame page(int kind, Random rnd, int w, int h) {
        int[] px = new int[w * h];
        int bg = kind == 0 ? 0xFF203050 : kind == 1 ? 0xFF402020 : 0xFF204020;
        java.util.Arrays.fill(px, bg);
        // 固定元素（不同 kind 位置 / 颜色不同）
        fill(px, w, h, 0.03, 0.03, 0.20, 0.10, kind == 0 ? 0xFFFFFFFF : kind == 1 ? 0xFFFFD040 : 0xFF40D0FF);   // 标题条
        fill(px, w, h, 0.60 + 0.05 * kind, 0.85, 0.30, 0.10, kind == 0 ? 0xFFFFC000 : 0xFFC0C0C0);               // 按钮
        fill(px, w, h, 0.05, 0.20 + 0.05 * kind, 0.35, 0.50, 0xFFE0E0E0 - kind * 0x101010);                       // 面板
        // 动态内容：右侧一大块随机色块（相当于队伍头像、任务列表）
        for (int k = 0; k < 6; k++) {
            fill(px, w, h, 0.50 + rnd.nextDouble() * 0.40, 0.10 + rnd.nextDouble() * 0.55,
                    0.05 + rnd.nextDouble() * 0.10, 0.05 + rnd.nextDouble() * 0.15, 0xFF000000 | rnd.nextInt(0xFFFFFF));
        }
        // 轻微噪声
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int n = rnd.nextInt(7) - 3;
            int r = clamp(((c >> 16) & 0xFF) + n), g = clamp(((c >> 8) & 0xFF) + n), bl = clamp((c & 0xFF) + n);
            px[i] = 0xFF000000 | r << 16 | g << 8 | bl;
        }
        Frame f = new Frame(px, w, h, w * 4, h * 4, 0, 0);
        return f;
    }

    static int clamp(int v) { return Math.max(0, Math.min(255, v)); }

    static void fill(int[] px, int w, int h, double l, double t, double ww, double hh, int color) {
        int x0 = (int) (l * w), y0 = (int) (t * h), x1 = Math.min(w, (int) ((l + ww) * w)), y1 = Math.min(h, (int) ((t + hh) * h));
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) px[y * w + x] = color;
    }

    static SceneBank bank() {
        SceneBank b = new SceneBank();
        b.declare("entry", "委托主界面", false);
        b.declare("form", "编队界面", false);
        b.declare("result", "结算界面", false);
        b.declare("other", "其他界面", true);
        return b;
    }

    static void addPages(SceneBank bank, String id, int kind, int n, Random rnd, boolean builtin) {
        for (int i = 0; i < n; i++) {
            Frame f = page(kind, rnd, 403, 180);
            SceneBank.Sample s = new SceneBank.Sample(SceneGrid.cells(f), SceneGrid.aspect(f.srcW, f.srcH), 1000 + i);
            if (builtin) bank.addBuiltin(id, s); else bank.addMine(id, s);
        }
    }

    static void sceneBank() {
        section("SceneBank：学固定元素、认界面、反例、存取");
        Random rnd = new Random(11);
        SceneBank b = bank();
        addPages(b, "entry", 0, 3, rnd, true);
        addPages(b, "form", 1, 3, rnd, true);
        addPages(b, "result", 2, 3, rnd, true);
        int asp = SceneGrid.aspect(1612, 720);
        check(b.hasModels(asp), "有样本：这个屏幕比例下可用");
        check(!b.hasModels(SceneGrid.aspect(1080, 2400)), "竖屏比例没有样本：不可用，不会拿横屏的特征去乱认");

        int ok = 0, tt = 0;
        for (int kind = 0; kind < 3; kind++) {
            String id = new String[]{"entry", "form", "result"}[kind];
            for (int rep = 0; rep < 10; rep++) {
                Frame f = page(kind, rnd, 403, 180);          // 没见过的一帧：动态内容不同、噪声不同
                SceneBank.Match m = b.match(SceneGrid.cells(f), asp);
                tt++;
                if (m != null && m.id.equals(id)) ok++;
            }
        }
        check(ok == tt, "没见过的帧（动态内容不同）：30/30 认对（" + ok + "/" + tt + "）");

        // 完全无关的画面：全黑 / 全白 / 随机
        int[] black = new int[403 * 180];
        java.util.Arrays.fill(black, 0xFF000000);
        Frame fb = new Frame(black, 403, 180, 1612, 720, 0, 0);
        check(b.match(SceneGrid.cells(fb), asp) == null, "全黑画面不会被认成任何界面");
        int[] rn = new int[403 * 180];
        for (int i = 0; i < rn.length; i++) rn[i] = 0xFF000000 | rnd.nextInt(0xFFFFFF);
        check(b.match(SceneGrid.cells(new Frame(rn, 403, 180, 1612, 720, 0, 0)), asp) == null, "随机噪声不会被认成任何界面");

        // 换了「动态内容」之外的固定元素 → 不是这个界面
        Frame k0 = page(0, rnd, 403, 180);
        fill(k0.px, 403, 180, 0.0, 0.0, 1.0, 1.0, 0xFF808080);          // 整屏换成另一种灰
        check(b.match(SceneGrid.cells(k0), asp) == null, "整屏换了：认不出");

        // 存取
        String text = b.serialize(false);
        SceneBank c = bank();
        int n = c.load(text, true);
        check(n == 9, "导出再导入：9 张样本（" + n + "）");
        Frame probe = page(1, rnd, 403, 180);
        SceneBank.Match m2 = c.match(SceneGrid.cells(probe), asp);
        check(m2 != null && m2.id.equals("form"), "导入后识别结果一样");
        SceneBank d = bank();
        check(d.load("乱七八糟\nscene x\ns 1 2 3\nscene entry + 委托主界面\ns abc def 00\ns 2240 1 zz", true) == 0, "损坏的文件：跳过，不抛异常");
        check(d.load(null, true) == 0, "空内容");

        // 「我录的」优先于内置；最多 8 张
        SceneBank e = bank();
        addPages(e, "entry", 0, 2, rnd, true);
        check(e.mineCount("entry") == 0 && e.builtinCount("entry") == 2, "样本计数：内置 2，我录的 0");
        addPages(e, "entry", 1, 3, rnd, false);          // 用户录的是另一种排版
        check(e.mineCount("entry") == 3, "录了 3 张");
        for (int i = 0; i < 10; i++) addPages(e, "entry", 1, 1, rnd, false);
        check(e.mineCount("entry") == SceneBank.MAX_MINE, "最多留 " + SceneBank.MAX_MINE + " 张，旧的先丢");
        e.clearMine("entry");
        check(e.mineCount("entry") == 0 && e.hasModels(asp), "清除我录的：退回内置");
        String mine = e.serialize(true);
        check(!mine.contains("scene entry"), "「只导出我录的」时，内置的不会混进去");
    }

    static void sceneTask() {
        section("SceneTask：缩略图 → 界面 id");
        Random rnd = new Random(5);
        SceneBank b = bank();
        addPages(b, "entry", 0, 3, rnd, true);
        addPages(b, "form", 1, 3, rnd, true);
        SceneTask t = new SceneTask(b, new Pacer(1000, 1000, 5000, 0.45, 3, 3));
        check(t.sampleWidth() == SceneGrid.SAMPLE_W && t.id().equals("scene"), "声明：只要缩略图");
        Outcome o = t.run(page(1, rnd, 403, 180), 0);
        check(o.hit && "form".equals(o.tag), "认出编队界面：tag=form（" + o.text + "）");
        Outcome o2 = t.run(page(2, rnd, 403, 180), 0);
        check(!o2.hit && !o2.evidence && o2.tag == null, "不是已知界面：不算故障、不留证据图");
        Frame vertical = new Frame(new int[100 * 240], 100, 240, 1080, 2400, 0, 0);
        Outcome o3 = t.run(vertical, 0);
        check(!o3.hit && o3.text.contains("没有这个屏幕比例"), "屏幕比例没录过：说明原因");
        // 经 hub 分发：任务拿到的是缩略图，不是裁剪
        VisionHub hub = new VisionHub();
        hub.register(t);
        Frame big = new Frame(new int[0], 0, 0, 1612, 720, 0, 0);
        big.small = page(0, rnd, 403, 180);
        List<VisionHub.Run> runs = hub.dispatch(big, hub.due(0), 5, 0, null);
        check(runs.size() == 1 && "entry".equals(runs.get(0).outcome.tag), "hub.dispatch：认界面任务读的是 frame.small");
        check(VisionHub.rois(hub.due(100000)).length == 0 && VisionHub.sampleWidth(hub.due(100000)) == SceneGrid.SAMPLE_W,
                "取帧请求：认界面任务不占原尺寸区域，只要缩略图");
    }

    // ------------------------------------------------------------ 节奏切换

    /** 剧本里的一段：[from, to) 秒内屏幕是什么样 */
    static final class Seg {
        final int from, to; final String scene; final boolean hud;
        Seg(int from, int to, String scene, boolean hud) { this.from = from; this.to = to; this.scene = scene; this.hud = hud; }
    }

    static final class Script {
        final List<Seg> segs = new ArrayList<Seg>();
        Script add(int from, int to, String scene, boolean hud) { segs.add(new Seg(from, to, scene, hud)); return this; }
        Seg at(long tMs) {
            long s = tMs / 1000;
            for (Seg g : segs) if (s >= g.from && s < g.to) return g;
            return null;
        }
    }

    /** 体力条模拟：初始值 v0，真实恢复点在 first + k·6 分钟；consumeAt 之后再 -cost */
    static final class Sim {
        final Script script;
        long t0;                     // 剧本 0 秒对应的绝对时刻
        int v0 = 150; long first; int consumed; long consumeAtMs = Long.MAX_VALUE; int lastShown = -1;
        Sim(Script s) { script = s; }
        int value(long now) {
            long rel = now - t0;
            int v = v0 + (rel >= first ? 1 + (int) ((rel - first) / 360000L) : 0);
            if (rel >= consumeAtMs) v -= consumed;
            return v;
        }
    }

    static final class SimScene extends VisionTask {
        final Sim sim; String prev = "";
        SimScene(Sim sim, Cadence c) { super(c); this.sim = sim; }
        public String id() { return SceneTask.ID; }
        public String title() { return "界面"; }
        public Roi roi() { return Roi.FULL; }
        @Override public int sampleWidth() { return 400; }
        public Outcome run(Frame f, long now) {
            Seg g = sim.script.at(now - sim.t0);
            String sc = g == null ? null : g.scene;
            boolean ch = !(sc == null ? "" : sc).equals(prev);
            prev = sc == null ? "" : sc;
            return sc == null ? Outcome.none("无") : Outcome.found("界面 " + sc, ch).withTag(sc);
        }
    }

    static final class SimHud extends VisionTask {
        final Sim sim;
        SimHud(Sim sim, Cadence c) { super(c); this.sim = sim; }
        public String id() { return "stamina"; }
        public String title() { return "体力"; }
        public Roi roi() { return StaminaTask.STRIP; }
        public Outcome run(Frame f, long now) {
            Seg g = sim.script.at(now - sim.t0);
            if (g == null || !g.hud) return Outcome.miss("没有体力条");
            int v = sim.value(now);
            boolean ch = v != sim.lastShown;
            sim.lastShown = v;
            return Outcome.found("体力 " + v, ch);
        }
    }

    /** 模拟一段时间：返回每次取帧的时刻（相对剧本 0 秒，毫秒） */
    static List<Long> simulate(Sim sim, StaminaFlow flow, long costMs, long endMs, List<String> phases) {
        VisionHub hub = new VisionHub();
        hub.setListener(flow);
        hub.register(new SimScene(sim, flow.cadence()));
        hub.register(new SimHud(sim, flow.cadence()));
        Frame frame = Frame.whole(new int[1612 * 720], 1612, 720);      // 体力任务要裁右上角条带，所以给一整屏
        frame.small = new Frame(new int[10], 5, 2, 1612, 720, 0, 0);
        long now = sim.t0;
        hub.wake(now);
        List<Long> caps = new ArrayList<Long>();
        int guard = 0;
        while (now - sim.t0 < endMs && guard++ < 100000) {
            List<VisionTask> due = hub.due(now);
            if (!due.isEmpty()) {
                caps.add(now - sim.t0);
                // 和 CaptureService 一致：以「开始取帧」的时刻为准算下次到期，取帧本身的耗时计入占用
                hub.dispatch(frame, due, costMs, now, null);
                if (phases != null) phases.add((now - sim.t0) + ":" + flow.phase());
                now += costMs;
            }
            long wait = hub.nextDelay(now);
            now += Math.max(1, wait);
        }
        return caps;
    }

    static int countIn(List<Long> caps, long from, long to) {
        int n = 0;
        for (long c : caps) if (c >= from && c < to) n++;
        return n;
    }

    static long firstAtOrAfter(List<Long> caps, long t) {
        for (long c : caps) if (c >= t) return c;
        return Long.MAX_VALUE;
    }

    static long maxGap(List<Long> caps, long from, long to) {
        long prev = -1, mx = 0;
        for (long c : caps) {
            if (c < from) continue;
            if (c >= to) break;
            if (prev >= 0) mx = Math.max(mx, c - prev);
            prev = c;
        }
        return mx;
    }

    static void flowTimeline() {
        section("StaminaFlow：按界面切换节奏（一次完整的「委托 → 战斗 → 结算 → 回来」）");
        // 剧本（秒）：0–5 主城；5–15 委托主界面；15–25 关卡列表（有体力条）；25–40 编队；40–220 战斗；
        //            220–230 结算弹窗（体力条在背后）；230–1200 回到关卡列表，体力条一直在
        Script sc = new Script()
                .add(5, 15, "entry", false)
                .add(15, 25, null, true)
                .add(25, 40, "form", true)
                .add(220, 230, "result", true)
                .add(230, 1200, null, true);
        Sim sim = new Sim(sc);
        sim.t0 = 1_000_000;
        sim.consumeAtMs = 225_000;                 // 在结算那一刻扣 30
        sim.consumed = 30;
        sim.first = 1_100_000;                     // 恢复点在剧本第 1100 秒（体力条回来之后）
        StaminaFlow flow = new StaminaFlow();
        final Sim s2 = sim;
        flow.setTickHint(new StaminaFlow.TickHint() {
            @Override public long msToNextTick(long now) {
                long rel = now - s2.t0;
                long nxt = rel < s2.first ? s2.first : s2.first + ((rel - s2.first) / 360000L + 1) * 360000L;
                return nxt - rel;
            }
        });
        List<String> phases = new ArrayList<String>();
        List<Long> caps = simulate(sim, flow, 300, 1_200_000, phases);

        check(countIn(caps, 0, 5000) <= 3, "主城里（什么都没有）：前 5 秒最多取 3 次（" + countIn(caps, 0, 5000) + "）");
        check(maxGap(caps, 5000, 15000) <= 1000 + 5, "委托主界面：高频，间隔不超过 1 秒（" + maxGap(caps, 5000, 15000) + " ms）");
        long firstSeen = firstAtOrAfter(caps, 5000);
        check(firstSeen - 5000 <= 8000, "进入委托主界面后 " + (firstSeen - 5000) + " ms 内被认出（找界面最慢 8 秒一次）");
        long hudFirst = firstAtOrAfter(caps, 15000);
        check(hudFirst - 15000 <= 1000, "到关卡列表（体力条出现）后 " + (hudFirst - 15000) + " ms 内读到（委托界面里是 1 秒一次）");
        check(maxGap(caps, 25000, 40000) <= 1005, "编队界面：高频");
        int battle = countIn(caps, 45000, 215000);
        check(battle <= 170 / 8 + 2 && battle >= 170 / 8 - 3, "战斗 170 秒：约 8 秒一次，共 " + battle + " 次（不是 170 次）");
        long resultSeen = firstAtOrAfter(caps, 220000);
        check(resultSeen - 220000 <= 8000, "结算弹窗出现后 " + (resultSeen - 220000) + " ms 内被认出（战斗中 8 秒一次）");
        long back = firstAtOrAfter(caps, 230000);
        check(back - 230000 <= 1005, "弹窗关闭后 " + (back - 230000) + " ms 内读到新体力（结算时是 1 秒一次）");
        int afterBack = countIn(caps, 230000, 245000);
        check(afterBack >= 3 && afterBack <= 16, "回来后高频确认几次就转低频（15 秒内 " + afterBack + " 次）");
        check(maxGap(caps, 260000, 340000) >= 9900 && maxGap(caps, 260000, 340000) <= 10100, "读数稳定：约 10 秒一次（最大间隔 " + maxGap(caps, 260000, 340000) + " ms）");
        check(phases.get(phases.size() - 1).endsWith("STEADY") || phases.get(phases.size() - 1).endsWith("WATCH"), "最后停在稳定 / 观察阶段（" + phases.get(phases.size() - 1) + "）");

        // 恢复点：真实恢复点在 1100 秒。有预计时在 [-5 秒, +8 秒] 加密，读数变化最晚 1.5 秒后被看到
        long tick = 1_100_000 - 0;
        long seen = firstAtOrAfter(caps, tick);
        check(seen - tick <= 1500 + 300, "恢复点 +1：踩点误差 " + (seen - tick) + " ms（有预计，加密到 1.5 秒）");
        check(countIn(caps, tick - 5000, tick + 3000) >= 4, "恢复点前后加密取帧");
        check(countIn(caps, 1_020_000, 1_090_000) <= 8, "离恢复点还远的时候不加密（70 秒内 " + countIn(caps, 1_020_000, 1_090_000) + " 次）");

        // 没有预计：靠 10 秒一次踩点，误差 ≤ 10 秒
        Sim sim2 = new Sim(sc);
        sim2.t0 = 1_000_000; sim2.consumeAtMs = 225_000; sim2.consumed = 30; sim2.first = 1_100_000;
        StaminaFlow f2 = new StaminaFlow();
        List<Long> caps2 = simulate(sim2, f2, 300, 1_200_000, null);
        long seen2 = firstAtOrAfter(caps2, 1_100_000);
        check(seen2 - 1_100_000 <= 10300, "没有恢复点预计：误差 " + (seen2 - 1_100_000) + " ms（≤ 10 秒）");

        // 总量：1 Hz 持续取帧（1.3.0014）20 分钟约 1200 次；按界面切换后少得多
        check(caps.size() < 1200 / 3, "20 分钟共取帧 " + caps.size() + " 次（1.3.0014 的 1 秒一次是 1200 次）");
    }

    static void flowPolicy() {
        section("StaminaFlow：状态转换、限流、失败退避");
        // 找界面：越找不到越慢，最慢 8 秒
        StaminaFlow f = new StaminaFlow();
        long now = 0, last = 0;
        for (int i = 0; i < 12; i++) {
            f.observe(true, null, true, false, false, 100, now);
            last = f.delayMs(now);
            now += last;
        }
        check(last == StaminaFlow.FIND_MAX_MS, "什么都没有：退避到 " + last + " ms 为止");

        // 体力条第一次出现：转 WATCH，高频；连续 3 次读数不变转 STEADY
        f.observe(true, null, true, true, true, 100, now);
        check(f.phase() == StaminaFlow.Phase.WATCH && f.delayMs(now) == StaminaFlow.HIGH_MS, "第一次看到体力条：高频观察");
        for (int i = 0; i < 3; i++) { now += 1000; f.observe(true, null, true, true, false, 100, now); }
        check(f.phase() == StaminaFlow.Phase.STEADY && f.delayMs(now) == StaminaFlow.STEADY_MS, "连续 3 次没变：转稳定，低频");

        // 稳定时读数变了：回到观察
        now += 10000;
        f.observe(true, null, true, true, true, 100, now);
        check(f.phase() == StaminaFlow.Phase.WATCH, "稳定时读数变了：回到高频观察");

        // 编队之后体力条消失 = 战斗
        StaminaFlow g = new StaminaFlow();
        g.observe(true, "form", true, true, true, 100, 0);
        check(g.phase() == StaminaFlow.Phase.FORM && g.delayMs(0) == StaminaFlow.HIGH_MS, "编队界面：高频");
        g.observe(true, null, true, false, false, 100, 1000);
        check(g.phase() == StaminaFlow.Phase.BATTLE && g.delayMs(1000) == StaminaFlow.BATTLE_MS, "编队之后体力条没了：当作进了战斗，低频");
        g.observe(true, "result", true, true, false, 100, 200000);
        check(g.phase() == StaminaFlow.Phase.RESULT, "战斗中认出结算弹窗：切到结算");
        g.observe(true, null, true, false, false, 100, 205000);
        check(g.phase() == StaminaFlow.Phase.RETURN && g.delayMs(205000) == StaminaFlow.HIGH_MS, "弹窗关了：等体力条，高频");
        g.observe(true, null, true, true, true, 100, 206000);
        g.observe(true, null, true, true, false, 100, 207000);
        g.observe(true, null, true, true, false, 100, 208000);
        check(g.phase() == StaminaFlow.Phase.STEADY, "体力条回来、读数不再变：转稳定");

        // 战斗时间太长：放弃，回到找界面
        StaminaFlow h = new StaminaFlow();
        h.observe(true, "battle", false, false, false, 100, 0);
        check(h.phase() == StaminaFlow.Phase.BATTLE, "认出战斗界面（用户录过的话）");
        h.observe(true, null, true, false, false, 100, StaminaFlow.BATTLE_MAX_MS + 10);
        check(h.phase() == StaminaFlow.Phase.FIND, "战斗超过 15 分钟还没动静：回到找界面");

        // 停在委托界面不动：25 秒后降到中频
        StaminaFlow e = new StaminaFlow();
        e.observe(true, "entry", true, false, false, 100, 0);
        check(e.delayMs(1000) == StaminaFlow.HIGH_MS && e.delayMs(StaminaFlow.HOLD_MS + 1000) == StaminaFlow.MID_MS, "停在委托界面：25 秒后高频 → 3 秒");
        e.observe(true, null, true, false, false, StaminaFlow.LINGER_MS + 1000, StaminaFlow.LINGER_MS + 1000);
        check(e.phase() == StaminaFlow.Phase.FIND, "离开委托界面又没有体力条：回到找界面");

        // 限流：单次取帧 1 秒 → 间隔 ≥ 1/0.45 秒
        StaminaFlow c = new StaminaFlow();
        for (int i = 0; i < 6; i++) c.observe(true, "entry", true, false, false, 1000, i * 3000);
        long d = c.delayMs(20000);
        check(d >= 2200 && d <= 2300, "取帧要 1 秒：高频也不会超过 45% 占用（间隔 " + d + " ms）");

        // 失败退避
        StaminaFlow x = new StaminaFlow();
        x.observe(true, "entry", true, false, false, 100, 0);
        long d0 = x.delayMs(0);
        x.cadence().captureFailed(); x.cadence().captureFailed();
        long d1 = x.delayMs(0);
        for (int i = 0; i < 8; i++) x.cadence().captureFailed();
        long d2 = x.delayMs(0);
        check(d1 >= d0 * 2 && d2 > d1 && d2 <= 30000, "取帧失败：间隔 " + d0 + " → " + d1 + " → " + d2 + " ms，逐步退避");
        x.observe(true, "entry", true, false, false, 100, 5000);
        check(x.delayMs(5000) == d0, "取帧恢复：退避清零");

        // reset / wake
        x.cadence().reset();
        check(x.phase() == StaminaFlow.Phase.FIND, "回到游戏：从找界面重新开始");
        check(x.describe(0).contains("找界面"), "describe：" + x.describe(0));
    }

    static void run() {
        thumbnails();
        sceneBank();
        sceneTask();
        flowTimeline();
        flowPolicy();
    }
}
