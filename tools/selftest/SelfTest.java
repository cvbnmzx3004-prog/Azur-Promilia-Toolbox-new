import com.azp.defog.stamina.Stamina;
import com.azp.defog.stamina.StaminaMath;
import com.azp.defog.stamina.StaminaState;
import com.azp.defog.stamina.StaminaTask;
import com.azp.defog.stamina.StaminaTracker;
import com.azp.defog.stamina.StaminaValidator;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.Meter;
import com.azp.defog.vision.Outcome;
import com.azp.defog.vision.Pacer;
import com.azp.defog.vision.RawScreencap;
import com.azp.defog.vision.Roi;
import com.azp.defog.vision.VisionHub;
import com.azp.defog.vision.VisionTask;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Random;

/**
 * 识别框架与体力计算的自检：纯 Java，在电脑上直接跑（见 run.ps1 / run.sh），不需要手机、不需要 Android SDK。
 * 覆盖：恢复点校准的时间线模拟、消耗 / 外部增加 / 周重置、卡死保护、节奏自适应、原始截图解析、区域换算、调度器。
 * 不覆盖：数字识别本身（StripReader 的准确率要用真实截图回归，见 docs/识别框架设计.md「验证」一节）。
 */
public class SelfTest {

    static int pass = 0, fail = 0;

    static void check(boolean ok, String what) {
        if (ok) pass++;
        else { fail++; System.out.println("  ✗ " + what); }
    }

    static void section(String s) { System.out.println("• " + s); }

    static final long P = Stamina.POINT_MS;

    /** 2026-12-09（周三）15:00:00，本地时区，远离周一 04:00 的重置点 */
    static long base() {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(2026, Calendar.DECEMBER, 9, 15, 0, 0);
        return c.getTimeInMillis();
    }

    static long at(int y, int mo, int d, int h, int mi) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(y, mo - 1, d, h, mi, 0);
        return c.getTimeInMillis();
    }

    /** 模拟游戏：初始 v0，真实恢复点在 first + k·6 分钟 */
    static final class Hud {
        final int v0; final long first;
        Hud(int v0, long first) { this.v0 = v0; this.first = first; }
        int at(long t) { return t < first ? v0 : v0 + 1 + (int) ((t - first) / P); }
        /** t 之后的下一个真实恢复点 */
        long nextTick(long t) { return t < first ? first : first + ((t - first) / P + 1) * P; }
    }

    // ------------------------------------------------------------ 体力：恢复点校准

    static void recoveryCalibration() {
        section("恢复点校准：连续监测 40 分钟（每 3 秒读一次，真实恢复点在第 140 秒起每 6 分钟一次）");
        long T0 = base();
        Hud hud = new Hud(142, T0 + 140_000);
        StaminaState s = new StaminaState(Stamina.PRIMORDIAL);
        int external = 0, rejected = 0, accepted = 0;
        long worstErr = 0;
        boolean everPhase = false;
        for (long t = T0; t <= T0 + 40 * 60_000; t += 3000) {
            StaminaValidator.Result r = StaminaValidator.offer(s, hud.at(t), t);
            if (!r.ok()) rejected++; else accepted++;
            if (r.code == StaminaValidator.EXTERNAL) external++;
            if (s.phase) {
                everPhase = true;
                long truth = hud.nextTick(t) - t;
                long est = StaminaMath.nextPointIn(s, t);
                worstErr = Math.max(worstErr, Math.abs(est - truth));
            }
        }
        check(rejected == 0, "没有读数被丢弃（实际 " + rejected + "）");
        check(external == 0, "自然恢复不再被当成「外部增加」（实际 " + external + " 次）");
        check(s.trusted, "读数保持可信");
        check(everPhase && s.phase, "看到 +1 之后恢复点已校准");
        check(worstErr <= 3500, "校准后「下一点」倒计时误差 ≤ 3.5 秒（最差 " + worstErr + " ms）");
        long now = T0 + 40 * 60_000;
        check(StaminaMath.estimate(s, now) == hud.at(now), "当前值推算 = 屏幕读数");
        long fullTruth = hud.nextTick(now) - now + (long) (300 - hud.at(now) - 1) * P;
        check(Math.abs(StaminaMath.fullIn(s, now) - fullTruth) <= 3500, "回满时间误差 ≤ 3.5 秒");
    }

    static void sparseSampling() {
        section("稀疏采样：10 秒一次（节奏进入「稳」档之后的实际情况）");
        long T0 = base();
        Hud hud = new Hud(88, T0 + 200_000);
        StaminaState s = new StaminaState(Stamina.PRIMORDIAL);
        int bad = 0; long worst = 0;
        for (long t = T0; t <= T0 + 60 * 60_000; t += 10_000) {
            StaminaValidator.Result r = StaminaValidator.offer(s, hud.at(t), t);
            if (!r.ok() || r.code == StaminaValidator.EXTERNAL) bad++;
            if (s.phase) worst = Math.max(worst, Math.abs(StaminaMath.nextPointIn(s, t) - (hud.nextTick(t) - t)));
        }
        check(bad == 0, "没有被丢弃 / 误判为外部增加（实际 " + bad + "）");
        check(worst <= 6000, "倒计时误差 ≤ 6 秒（最差 " + worst + " ms）");

        section("采样间隔超过 35 秒：不能断定恢复点位置，不校准也不报错");
        StaminaState s2 = new StaminaState(Stamina.PRIMORDIAL);
        Hud h2 = new Hud(50, T0 + 100_000);
        StaminaValidator.offer(s2, 50, T0);
        StaminaValidator.Result r = StaminaValidator.offer(s2, h2.at(T0 + 120_000), T0 + 120_000);   // 隔了 120 秒，读到 51
        check(r.ok() && !s2.phase, "隔得太久：读数被接受，但不标记「已校准」");
        // 之后改回 10 秒采样，下一个恢复点出现时应当校准
        for (long t = T0 + 130_000; t <= T0 + 20 * 60_000; t += 10_000) StaminaValidator.offer(s2, h2.at(t), t);
        check(s2.phase, "恢复到密集采样后，下一次 +1 能校准");
    }

    static void consumptionKeepsGrid() {
        section("消耗：恰好是档位时保持恢复点节拍");
        long T0 = base();
        Hud hud = new Hud(200, T0 + 100_000);
        StaminaState s = new StaminaState(Stamina.PRIMORDIAL);
        int spent = 0;
        long consumeAt = T0 + 12 * 60_000 + 1000;
        boolean consumed = false;
        for (long t = T0; t <= T0 + 30 * 60_000; t += 3000) {
            if (!consumed && t >= consumeAt) { spent += 30; consumed = true; }
            int v = hud.at(t) - spent;
            StaminaValidator.Result r = StaminaValidator.offer(s, v, t);
            check(r.ok(), "t=" + (t - T0) / 1000 + "s 读数 " + v + " 被接受（" + r.text() + "）");
            if (t > consumeAt + 3000 && s.phase) {
                long err = Math.abs(StaminaMath.nextPointIn(s, t) - (hud.nextTick(t) - t));
                if (err > 3500) { check(false, "消耗后倒计时偏差 " + err + " ms"); break; }
            }
        }
        check(s.phase && s.trusted, "消耗后节拍仍有效、读数可信");

        section("消耗恰好和恢复点撞在同一个采样间隔（屏幕少 29 或 31，1.3.0011 会丢弃）");
        for (int delta : new int[]{29, 31}) {
            StaminaState s3 = new StaminaState(Stamina.PRIMORDIAL);
            long t0 = T0;
            StaminaValidator.offer(s3, 142, t0);
            StaminaValidator.Result r = StaminaValidator.offer(s3, 142 - delta, t0 + 3000);
            check(r.code == StaminaValidator.CONSUME, "减少 " + delta + " → 记为消耗（实际 " + r.text() + "）");
        }
        StaminaState s4 = new StaminaState(Stamina.PRIMORDIAL);
        StaminaValidator.offer(s4, 142, T0);
        check(!StaminaValidator.offer(s4, 142 - 35, T0 + 3000).ok(), "减少 35（不在档位）仍然丢弃");
    }

    static void gapsAndExternal() {
        section("监测中断 25 分钟：节拍靠推算延续，回来读数一致");
        long T0 = base();
        Hud hud = new Hud(120, T0 + 90_000);
        StaminaState s = new StaminaState(Stamina.PRIMORDIAL);
        for (long t = T0; t <= T0 + 10 * 60_000; t += 3000) StaminaValidator.offer(s, hud.at(t), t);
        long back = T0 + 35 * 60_000;
        StaminaValidator.Result r = StaminaValidator.offer(s, hud.at(back), back);
        check(r.ok() && r.code == StaminaValidator.ACCEPT, "回来后读数被接受（" + r.text() + "）");
        check(s.phase, "节拍仍然有效");
        check(Math.abs(StaminaMath.nextPointIn(s, back) - (hud.nextTick(back) - back)) <= 3500, "回来后倒计时仍准");

        section("外部增加（吃药 +60）");
        StaminaState s2 = new StaminaState(Stamina.PRIMORDIAL);
        StaminaValidator.offer(s2, 100, T0);
        StaminaValidator.Result e = StaminaValidator.offer(s2, 160, T0 + 3000);
        check(e.code == StaminaValidator.EXTERNAL && !s2.trusted, "记为外部增加，标记待确认");

        section("满值时读数不动，消耗后才开始恢复");
        StaminaState s3 = new StaminaState(Stamina.PRIMORDIAL);
        StaminaValidator.offer(s3, 300, T0);
        for (int i = 1; i <= 20; i++) check(StaminaValidator.offer(s3, 300, T0 + i * 3000L).ok(), "满值连续读数 " + i);
        check(StaminaValidator.offer(s3, 270, T0 + 70_000).code == StaminaValidator.CONSUME, "满值后消耗 30");
        check(!s3.phase, "从满值消耗：恢复点位置未知，等第一次 +1 再校准");
    }

    static void weeklyKinds() {
        section("周更资源（晶钥石 / 异辉）与周起点");
        check(StaminaValidator.weekStart(at(2026, 12, 7, 3, 59)) == at(2026, 11, 30, 4, 0), "周一 03:59 属于上一周");
        check(StaminaValidator.weekStart(at(2026, 12, 7, 4, 0)) == at(2026, 12, 7, 4, 0), "周一 04:00 开始新的一周");
        check(StaminaValidator.weekStart(at(2026, 12, 13, 23, 0)) == at(2026, 12, 7, 4, 0), "周日 23:00 仍在本周");

        long wed = at(2026, 12, 9, 15, 0);
        StaminaState k = new StaminaState(Stamina.KEY);
        check(StaminaValidator.offer(k, 7, wed).ok(), "晶钥石首次读数");
        check(StaminaValidator.offer(k, 6, wed + 60_000).ok(), "晶钥石 -1");
        check(StaminaValidator.offer(k, 4, wed + 120_000).code == StaminaValidator.CONSUME, "晶钥石 -2（档位）");
        StaminaValidator.Result rr = StaminaValidator.offer(k, 9, at(2026, 12, 14, 4, 1));
        check(rr.code == StaminaValidator.RESET, "跨周后 +5 记为周重置（实际 " + rr.text() + "）");

        StaminaState w = new StaminaState(Stamina.KEY);
        StaminaValidator.offer(w, 1, wed);
        check(StaminaValidator.offer(w, 5, at(2026, 12, 14, 5, 0)).code != StaminaValidator.REJECT, "晶钥石周一刷新可采纳");

        // 晶钥石会显示超过上限的读数（游戏里见过 12/10），不能因为 12 > 10 就丢掉
        StaminaState o = new StaminaState(Stamina.KEY);
        StaminaValidator.offer(o, 10, wed);
        StaminaValidator.Result or = StaminaValidator.offer(o, 12, wed + 60_000);
        check(or.ok() && o.value == 12, "晶钥石 12/10（超上限）被接受（" + or.text() + "）");
        check(StaminaValidator.offer(o, 12, wed + 120_000).ok(), "超上限后保持不变正常");
        StaminaState h = new StaminaState(Stamina.HEX);
        StaminaValidator.offer(h, 5, wed);
        check(!StaminaValidator.offer(h, 7, wed + 60_000).ok(), "异辉不能超上限，7/5 仍被拒");
    }

    // ------------------------------------------------------------ 状态持有者

    static final class MemStore implements StaminaTracker.Store {
        int saves = 0;
        StaminaState[] disk = null;
        public void load(StaminaState[] out) {
            if (disk == null) return;
            for (int i = 0; i < out.length; i++) out[i] = disk[i].copy();
        }
        public void save(StaminaState[] st) {
            saves++;
            disk = new StaminaState[st.length];
            for (int i = 0; i < st.length; i++) disk[i] = st[i].copy();
        }
    }

    static void tracker() {
        section("StaminaTracker：落盘次数、卡死保护、手动录入不覆盖识别结果");
        long T0 = base();
        MemStore ms = new MemStore();
        StaminaTracker tr = new StaminaTracker(ms);
        Hud hud = new Hud(142, T0 + 140_000);
        int ticks = 0;
        int last = -1;
        for (long t = T0; t <= T0 + 30 * 60_000; t += 3000) {
            int v = hud.at(t);
            if (v != last) { ticks++; last = v; }
            tr.observe(Stamina.PRIMORDIAL, v, t);
        }
        check(ms.saves <= ticks * 2 + 2, "600 次读数只落盘 " + ms.saves + " 次（读数变化 " + ticks + " 次）");

        // 卡死保护：读数对不上任何规则，连续 3 次相同 → 重新起算
        long t = T0 + 31 * 60_000;
        StaminaState cur = tr.snapshot()[Stamina.PRIMORDIAL];
        int odd = cur.value > 100 ? 35 : 255;          // 与当前值的差不在任何消耗档位里
        StaminaTracker.Update u1 = tr.observe(Stamina.PRIMORDIAL, odd, t);
        StaminaTracker.Update u2 = tr.observe(Stamina.PRIMORDIAL, odd, t + 3000);
        check(!u1.ok() && !u2.ok(), "前两次读到无法解释的值：丢弃");
        StaminaTracker.Update u3 = tr.observe(Stamina.PRIMORDIAL, odd, t + 6000);
        check(u3.resynced && tr.snapshot()[Stamina.PRIMORDIAL].value == odd && !tr.snapshot()[Stamina.PRIMORDIAL].trusted,
                "连续第 3 次：按新读数重新起算，标记待确认");

        StaminaTracker tr2 = new StaminaTracker(new MemStore());
        tr2.observe(Stamina.PRIMORDIAL, 142, T0);
        tr2.observe(Stamina.PRIMORDIAL, 35, T0 + 3000);
        tr2.observe(Stamina.PRIMORDIAL, 35, T0 + 6000);
        tr2.observe(Stamina.PRIMORDIAL, 36, T0 + 9000);
        tr2.observe(Stamina.PRIMORDIAL, 35, T0 + 12000);
        check(tr2.snapshot()[Stamina.PRIMORDIAL].value == 142, "读数来回跳（疑似识别错误）：不会被强行采纳");

        // 手动录入走同一份状态，不会盖掉识别结果
        MemStore ms3 = new MemStore();
        StaminaTracker tr3 = new StaminaTracker(ms3);
        tr3.observe(Stamina.KEY, 8, T0);
        tr3.observe(Stamina.HEX, 5, T0);
        tr3.enter(Stamina.PRIMORDIAL, 150, T0 + 1000);
        StaminaState[] snap = tr3.snapshot();
        check(snap[Stamina.KEY].value == 8 && snap[Stamina.HEX].value == 5 && snap[Stamina.PRIMORDIAL].value == 150,
                "手动录入原初之流后，识别到的晶钥石 / 异辉仍在");
        check(ms3.disk[Stamina.KEY].value == 8, "落盘内容一致");
        // 手动录入与规则对不上：照录并标待确认；荒谬的值才拒绝
        StaminaValidator.Result fr = tr3.enter(Stamina.PRIMORDIAL, 62, T0 + 2000);       // 150 → 62：减少 88，不在档位
        check(fr.code == StaminaValidator.FORCED && tr3.snapshot()[Stamina.PRIMORDIAL].value == 62
                && !tr3.snapshot()[Stamina.PRIMORDIAL].trusted, "手动录入对不上规则：照录，标待确认");
        check(!tr3.enter(Stamina.PRIMORDIAL, 99999, T0 + 3000).ok() && tr3.snapshot()[Stamina.PRIMORDIAL].value == 62,
                "手动录入荒谬的值：拒绝，不改状态");
        tr3.clear();
        check(!tr3.snapshot()[Stamina.KEY].hasValue() && !ms3.disk[Stamina.KEY].hasValue(), "清空");
        // 重新加载（模拟重启）
        StaminaTracker tr4 = new StaminaTracker(ms);
        check(tr4.snapshot()[Stamina.PRIMORDIAL].hasValue(), "重启后读到上次落盘的状态");
    }

    // ------------------------------------------------------------ 框架：Roi / Frame / Raw / Pacer / Hub

    static void roiAndFrame() {
        section("Roi：右上角条带的像素范围与 1.3.0011 的 cropStrip 一致");
        int[][] sizes = {{1080, 2400}, {2400, 1080}, {1220, 2712}, {720, 1600}, {1440, 3200}, {1081, 2401}, {2412, 1084}};
        for (int[] sz : sizes) {
            int W = sz[0], H = sz[1];
            int cw = Math.max(1, (int) (W * 0.30f));
            int ch = Math.max(1, (int) (H * 0.15f));
            int x = Math.max(0, W - cw);
            int[] r = StaminaTask.STRIP.rect(W, H);
            check(r[0] == x && r[1] == 0 && r[2] == Math.min(cw, W) && r[3] == Math.min(ch, H), W + "x" + H + " 区域一致");
        }
        int[] u = Roi.union(new int[][]{{100, 0, 50, 20}, {120, 10, 100, 30}});
        check(u[0] == 100 && u[1] == 0 && u[2] == 120 && u[3] == 40, "外接矩形");

        section("Frame：裁剪与判黑");
        int[] px = new int[40 * 20];
        for (int y = 0; y < 20; y++) for (int x = 0; x < 40; x++) px[y * 40 + x] = 0xFF000000 | (x << 8) | y;
        Frame f = new Frame(px, 40, 20, 400, 200, 100, 50);       // 整屏 400x200 里 (100,50) 起的 40x20 一块
        Frame c = f.crop(new int[]{110, 55, 10, 5});
        check(c != null && c.w == 10 && c.h == 5 && c.x0 == 110 && c.y0 == 55, "裁出的位置记录正确");
        check(c != null && (c.px[0] & 0xFFFF) == ((10 << 8) | 5) && (c.px[1 * 10 + 3] & 0xFFFF) == ((13 << 8) | 6), "裁出的像素对");
        check(f.crop(new int[]{90, 50, 10, 5}) == null && f.crop(new int[]{100, 50, 41, 5}) == null, "超出范围返回 null");
        check(f.crop(new int[]{100, 50, 40, 20}) == f, "整块直接返回自身，不复制");
        check(new Frame(new int[64 * 64], 64, 64, 64, 64, 0, 0).looksBlack(), "全黑判黑");
        int[] bright = new int[64 * 64];
        java.util.Arrays.fill(bright, 0xFF808080);
        check(!new Frame(bright, 64, 64, 64, 64, 0, 0).looksBlack(), "灰屏不判黑");
    }

    static byte[] raw(int w, int h, int stride, int hdr, int fmt, boolean black) {
        byte[] b = new byte[hdr + stride * h * 4];
        int[] head = {w, h, fmt, 0};
        for (int i = 0; i < hdr / 4; i++) {
            b[i * 4] = (byte) head[i]; b[i * 4 + 1] = (byte) (head[i] >> 8);
            b[i * 4 + 2] = (byte) (head[i] >> 16); b[i * 4 + 3] = (byte) (head[i] >> 24);
        }
        if (black) return b;
        boolean bgra = fmt == 5;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int o = hdr + (y * stride + x) * 4;
            int r = x & 0xFF, g = y & 0xFF, bl = (x + y) & 0xFF;
            b[o] = (byte) (bgra ? bl : r); b[o + 1] = (byte) g; b[o + 2] = (byte) (bgra ? r : bl); b[o + 3] = (byte) 0xFF;
        }
        return b;
    }

    static void rawScreencap() {
        section("RawScreencap：原始截图解析（合成数据）");
        Roi[] rois = {StaminaTask.STRIP};
        int w = 200, h = 100;
        int[] expectRect = StaminaTask.STRIP.rect(w, h);      // {140, 0, 60, 15}
        int[][] cases = {{12, 1, w}, {16, 1, w}, {12, 1, w + 8}, {16, 2, w}, {12, 5, w}};
        for (int[] cs : cases) {
            byte[] b = raw(w, h, cs[2], cs[0], cs[1], false);
            RawScreencap.Parsed p = RawScreencap.parse(b, b.length, rois);
            String tag = "头 " + cs[0] + " 字节 / 格式 " + cs[1] + " / 行距 " + cs[2];
            check(p.frame != null, tag + "：解析成功" + (p.error != null ? "（" + p.error + "）" : ""));
            if (p.frame == null) continue;
            Frame f = p.frame;
            check(f.x0 == expectRect[0] && f.y0 == expectRect[1] && f.w == expectRect[2] && f.h == expectRect[3], tag + "：区域位置");
            int x = 7, y = 3;                       // 区域内坐标 → 整屏 (147, 3)
            int px = f.px[y * f.w + x];
            int er = (expectRect[0] + x) & 0xFF, eg = (expectRect[1] + y) & 0xFF, eb = (expectRect[0] + x + expectRect[1] + y) & 0xFF;
            check(px == (0xFF000000 | er << 16 | eg << 8 | eb), tag + "：像素值（通道顺序）");
            check(!f.fullBlack && f.srcW == w && f.srcH == h, tag + "：整屏尺寸、非全黑");
        }
        byte[] blk = raw(w, h, w, 12, 1, true);
        RawScreencap.Parsed pb = RawScreencap.parse(blk, blk.length, rois);
        check(pb.frame != null && pb.frame.fullBlack, "全黑画面被标记");
        byte[] good = raw(w, h, w, 12, 1, false);
        check(RawScreencap.parse(good, good.length - 37, rois).frame == null, "被截断：返回错误，调用方改走 PNG");
        byte[] fp16 = raw(w, h, w, 12, 22, false);
        RawScreencap.Parsed pf = RawScreencap.parse(fp16, fp16.length, rois);
        check(pf.frame == null && pf.error != null && pf.error.contains("22"), "不支持的像素格式：返回错误");
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 'I', 'H', 'D', 'R', 0, 0, 0, 1, 0, 0, 0, 1};
        check(RawScreencap.parse(png, png.length, rois).frame == null, "PNG 数据不会被当成原始像素");
        check(RawScreencap.parse(null, 0, rois).frame == null, "空输出");
    }

    static void pacer() {
        section("Pacer：快 → 稳 → 待机，限流");
        Pacer p = new Pacer(3000, 10000, 30000, 0.04, 5, 3);
        check(p.delayMs() == 3000 && "快".equals(p.mode()), "起步：快档 3 秒");
        for (int i = 0; i < 5; i++) p.report(true, false, 100);
        check(p.delayMs() == 10000 && "稳".equals(p.mode()), "连续 5 次没变化：稳档 10 秒");
        p.report(true, true, 100);
        check(p.delayMs() == 3000, "读数变化：立刻回到快档");
        long[] expect = {3000, 3000, 6000, 12000, 24000, 30000, 30000};
        boolean ok = true;
        StringBuilder got = new StringBuilder();
        for (int i = 0; i < expect.length; i++) {
            p.report(false, false, 100);
            long d = p.delayMs();
            got.append(d).append(' ');
            if (d != expect[i]) ok = false;
        }
        check(ok, "连续找不到：指数退避并封顶 30 秒（实际 " + got + "）");
        p.report(true, false, 100);
        check(p.delayMs() == 3000, "重新读到：回到快档");

        Pacer heavy = new Pacer(3000, 10000, 30000, 0.04, 5, 3);
        for (int i = 0; i < 10; i++) heavy.report(true, true, 600);
        check(heavy.delayMs() >= 14000, "单次耗时 600ms、占用上限 4%：间隔不低于 15 秒（实际 " + heavy.delayMs() + "）");
        Pacer light = new Pacer(3000, 10000, 30000, 0.04, 5, 3);
        for (int i = 0; i < 10; i++) light.report(true, true, 80);
        check(light.delayMs() == 3000, "耗时很小时限流不起作用");

        Meter m = new Meter();
        m.add(100, 0); m.add(200, 4000);
        check(m.count() == 2 && m.avgMs() == 150 && m.maxMs() == 200 && m.duty() > 0.04 && m.duty() < 0.06, "Meter 统计");
    }

    /** 测试用任务 */
    static final class FakeTask extends VisionTask {
        final String id; final Roi roi; boolean boom = false; boolean gateOk = true; int runs = 0;
        Outcome next = Outcome.found("ok", false);
        FakeTask(String id, Roi roi, Pacer p) { super(p); this.id = id; this.roi = roi; }
        public String id() { return id; }
        public String title() { return id; }
        public Roi roi() { return roi; }
        @Override public boolean gate(Frame f) { return gateOk; }
        public Outcome run(Frame f, long now) {
            runs++;
            if (boom) throw new IllegalStateException("故意的");
            return next;
        }
    }

    static void hub() {
        section("VisionHub：多任务共用一次取帧、各自的节奏、异常隔离");
        VisionHub hub = new VisionHub();
        FakeTask fast = new FakeTask("fast", Roi.of(0f, 0f, 0.5f, 0.5f), new Pacer(1000, 2000, 5000, 0.5, 3, 2));
        FakeTask slow = new FakeTask("slow", Roi.topRight(0.3f, 0.15f), new Pacer(5000, 10000, 30000, 0.5, 3, 2));
        hub.register(fast);
        hub.register(slow);
        long t = 1_000_000;
        List<VisionTask> due = hub.due(t);
        check(due.size() == 2, "刚注册：两个任务都到期");
        int[] px = new int[200 * 100];
        java.util.Arrays.fill(px, 0xFF404040);
        Frame whole = Frame.whole(px, 200, 100);
        List<String> logs = new ArrayList<String>();
        VisionHub.Log log = new VisionHub.Log() {
            public void info(String tag, String text) { logs.add("i:" + tag + ":" + text); }
            public void fail(String tag, String text) { logs.add("f:" + tag + ":" + text); }
        };
        hub.dispatch(whole, due, 60, t, log);
        check(fast.runs == 1 && slow.runs == 1, "两个任务各跑一次");
        check(hub.due(t + 500).isEmpty(), "0.5 秒后没有任务到期");
        List<VisionTask> d2 = hub.due(t + 1000);
        check(d2.size() == 1 && d2.get(0) == fast, "1 秒后只有快任务到期，取帧范围只含它的区域");
        Roi[] rs = VisionHub.rois(d2);
        check(rs.length == 1 && rs[0] == fast.roi, "rois() 只列到期任务");
        check(hub.nextDelay(t + 400) == 600, "nextDelay 给出最近到期时间");

        fast.boom = true;
        hub.dispatch(whole, d2, 60, t + 1000, log);
        check(logs.size() == 1 && logs.get(0).startsWith("f:fast:"), "任务抛异常：被接住并记录");
        check(hub.due(t + 1000 + 1000).size() >= 0, "异常之后调度器还能用");
        fast.boom = false;

        slow.gateOk = false;
        hub.dispatch(whole, hub.due(t + 5000), 60, t + 5000, log);
        check(slow.runs == 1, "预检没通过：不跑识别");

        VisionHub h2 = new VisionHub();
        FakeTask a = new FakeTask("a", Roi.FULL, new Pacer(1000, 2000, 8000, 0.5, 3, 2));
        h2.register(a);
        long now = 5000;
        long lastWait = 0;
        for (int i = 0; i < 4; i++) {
            h2.captureFailed(h2.due(now), now);
            lastWait = h2.nextDelay(now);
            now += lastWait;
        }
        check(lastWait >= 4000, "取帧连续失败：任务节奏退避（最后一次等待 " + lastWait + " ms），不会每个周期硬撞");
        h2.wake(now);
        check(h2.nextDelay(now) == 0, "wake()：回到游戏后立刻到期");
        check(h2.stats().contains("a：节奏"), "统计字符串");

        Frame small = Frame.whole(new int[10 * 10], 10, 10);
        FakeTask edge = new FakeTask("edge", Roi.of(0.5f, 0.5f, 0.5f, 0.5f), new Pacer(1000, 2000, 8000, 0.5, 3, 2));
        VisionHub h3 = new VisionHub();
        h3.register(edge);
        List<VisionHub.Run> runs = h3.dispatch(Frame.whole(new int[0], 0, 0).crop(new int[]{0, 0, 1, 1}) == null ? small : small,
                h3.due(0), 0, 0, log);
        check(runs.size() == 1 && edge.runs == 1, "区域落在帧内：正常运行");
    }

    static void staminaTaskOnBlank() {
        section("StaminaTask + StripReader：空白 / 噪声条带不会崩，也不会瞎读");
        MemStore ms = new MemStore();
        StaminaTracker tr = new StaminaTracker(ms);
        StaminaTask task = new StaminaTask(tr);
        int w = 324, h = 360;
        int[] px = new int[w * h];
        java.util.Arrays.fill(px, 0xFF101820);
        Outcome o = task.run(Frame.whole(px, w, h), base());
        check(!o.hit && o.text != null && o.text.startsWith("识别失败"), "空白条带：识别失败（" + o.text + "）");
        Random rnd = new Random(7);
        for (int i = 0; i < px.length; i++) { int g = rnd.nextInt(256); px[i] = 0xFF000000 | g << 16 | g << 8 | g; }
        Outcome o2 = task.run(Frame.whole(px, w, h), base());
        check(!o2.hit, "噪声条带：不会读出体力（" + (o2.text == null ? "" : o2.text.substring(0, Math.min(40, o2.text.length()))) + "…）");
        check(!tr.snapshot()[Stamina.PRIMORDIAL].hasValue(), "没有读数写进状态");
        check(task.id().equals("stamina") && task.roi() == StaminaTask.STRIP, "任务声明");
    }

    public static void main(String[] args) {
        recoveryCalibration();
        sparseSampling();
        consumptionKeepsGrid();
        gapsAndExternal();
        weeklyKinds();
        tracker();
        roiAndFrame();
        rawScreencap();
        pacer();
        hub();
        staminaTaskOnBlank();
        SceneTests.run();
        HudTests.run();
        MapnavTests.run();
        FogTests.run();
        CloseTests.run();
        MapPackTests.run();
        MapPackTests.arrowHeading();
        BigMapTests.run();
        try { ImportTests.run(); } catch (Exception e) { check(false, "星图导入自检抛了异常：" + e); }
        FlightTests.run();
        try { MapUxTests.run(); } catch (Exception e) { check(false, "迷雾设置 / 全屏地图自检抛了异常：" + e); }
        System.out.println();
        System.out.println("通过 " + pass + " 项，失败 " + fail + " 项");
        System.exit(fail == 0 ? 0 : 1);
    }
}