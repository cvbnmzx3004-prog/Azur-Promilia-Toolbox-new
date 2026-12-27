package com.azp.defog.stamina;

import com.azp.defog.vision.Cadence;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.Outcome;
import com.azp.defog.vision.Pacer;
import com.azp.defog.vision.Roi;
import com.azp.defog.vision.VisionTask;

import java.util.List;

/**
 * 体力识别任务：右上角一小条 → StripReader 一次认出条带里所有的 N/M。
 *
 * 为什么不像原计划那样「三种资源各切一个小区域」：
 * 实测（20 张真实截图）把区域切窄之后，异辉 2/5 一次都读不到、晶钥只在 1 张上读到——
 * 窄区域的局部均值/邻域统计失真，反而破坏了分组。整条带一起认、再按上限分派，
 * 在危机讨伐的编队界面与结算界面上能同时读出 2/5 与 8/10。
 * 1.3.0013 真正修的是两处：① 贴边被切开的图标不再拖累整组；② 节奏从 20 秒级降到 1 秒。
 */
public final class StaminaTask extends VisionTask {

    /**
     * 取帧范围：右侧 30% 宽、顶部 15% 高（原初、晶钥、异辉都在这一块里）。
     * 高度保持 15%：tools/selftest 里有一组用例在核对「Roi 换算结果与 1.3.0011 的 cropStrip 完全一致」，
     * 改高度会让已经验证过的坐标全部位移，收益（少几行背景）远小于风险。
     */
    public static final Roi STRIP = Roi.topRight(0.30f, 0.15f);

    /**
     * 节奏：目标界面里 1 秒一次；连续没变化也不降频（晶钥石随时会被消耗）。
     * 连续 3 次认不到（战斗中、过场、别的界面）才退避到 5 秒。
     * duty 0.04 → 0.45：0.04 时「单帧 0.9 秒 ÷ 4% ≈ 22 秒」会把间隔死死按住，这是 1.3.0012 慢的真正原因。
     *
     * 1.3.0015 起，监测服务里这个任务的节奏由 StaminaFlow 接管（委托 / 编队 / 结算高频，战斗和读数稳定低频），
     * 这里的 Pacer 只在单独使用时生效（试截、自检）；占用上限 0.45 在 StaminaFlow 里同样保留。
     */
    private static Pacer defaultPacer() {
        return new Pacer(1000, 1000, 5000, 0.45, 5, 3);
    }

    private final StaminaTracker tracker;
    private final int[] lastRead = new int[Stamina.COUNT];

    public StaminaTask(StaminaTracker tracker) {
        this(tracker, defaultPacer());
    }

    /** 节奏由外部决定（StaminaFlow：委托界面高频、战斗中低频）时用这个 */
    public StaminaTask(StaminaTracker tracker, Cadence cadence) {
        super(cadence);
        this.tracker = tracker;
        java.util.Arrays.fill(lastRead, -1);
    }

    @Override public String id() { return "stamina"; }

    @Override public String title() { return "原初之流"; }

    @Override public Roi roi() { return STRIP; }

    @Override public Outcome run(Frame f, long now) {
        List<StripReader.Reading> list = StripReader.readAll(f.px, f.w, f.h);
        StringBuilder okText = new StringBuilder();
        StringBuilder bad = new StringBuilder();
        String lastReject = null;
        boolean hit = false, changed = false;

        for (StripReader.Reading r : list) {
            if (!r.ok()) { lastReject = r.reason; continue; }
            hit = true;
            StaminaTracker.Update u = tracker.observe(r.kind, r.current, now);
            if (u.ok()) {
                if (okText.length() > 0) okText.append("，");
                okText.append(r.text).append("·").append(Stamina.NAMES[r.kind]);
                if (u.resynced || !"已更新".equals(u.text())) okText.append("（").append(u.text()).append("）");
                if (lastRead[r.kind] != r.current) { changed = true; lastRead[r.kind] = r.current; }
            } else {
                lastReject = r.text + "·" + Stamina.SHORT[r.kind] + " 被丢弃：" + u.reason();
            }
        }
        if (okText.length() > 0) return Outcome.found("识别 " + okText, changed);

        String msg = "识别失败：" + (lastReject == null ? "条带里没有原初之流数字" : lastReject);
        String dbg = StripReader.lastDebug;
        if (dbg != null && dbg.length() > 0) {
            msg += "（" + (dbg.length() > 200 ? dbg.substring(0, 200) + "…" : dbg) + "）";
        }
        return hit ? Outcome.odd(msg, changed) : Outcome.miss(msg);
    }
}
