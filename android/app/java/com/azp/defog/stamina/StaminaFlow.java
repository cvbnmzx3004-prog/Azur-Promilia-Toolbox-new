package com.azp.defog.stamina;

import com.azp.defog.vision.Cadence;
import com.azp.defog.vision.SceneTask;
import com.azp.defog.vision.VisionHub;

import java.util.List;

/**
 * 体力识别的「节奏切换」：什么时候该高频、什么时候该低频，由「现在在哪个界面」决定。
 *
 * 想法来自实测反馈：消耗体力的流程是固定的——
 *   委托主界面（看不到体力条，但一定要经过）→ 关卡列表（有体力条）→ 编队 → 战斗 → 结算弹窗 → 回到有体力条的界面。
 * 体力只在「结算领取」时才会少，只在「回到有体力条的界面」时才第一次能读到新值；
 * 战斗那几分钟什么都读不到，没必要高频；读到值之后体力每 6 分钟才 +1，也不用一直高频。所以：
 *
 *   阶段          什么时候进入                                    频率
 *   找界面 FIND    游戏在前台，体力条和已知界面都没看到                   2→4→8 秒（越找不到越慢）
 *   委托界面 ENTRY  认出委托主界面                                  1 秒（停留超过 25 秒降到 3 秒）
 *   编队界面 FORM   认出编队界面                                    同上
 *   战斗中 BATTLE   编队之后体力条消失（或认出战斗界面）                8 秒
 *   结算界面 RESULT 认出结算弹窗                                    1 秒
 *   等体力条 RETURN 结算 / 战斗结束，体力条还没回来                    1 秒，直到连续 2 次读到且读数不再变
 *   刚看到 WATCH    体力条刚出现 / 读数刚变                          1 秒，连续 3 次读到且读数不再变后转稳定
 *   稳定 STEADY     读数稳定                                      10 秒；临近恢复点（已知）的 −5 秒 ~ +8 秒加密到 1.5 秒
 *
 * 「下一次体力值变更时校正恢复时间」：低频期间读数一变（恢复点到了 / 又消耗了），StaminaValidator 会据此校准；
 * 恢复点已经校准过的话，会在预计的恢复点前后加密，把恢复点踩得更准（误差从 ±5 秒缩到 ±1 秒左右）。
 *
 * 不管哪个阶段，间隔都不小于「平均耗时 ÷ 45%」：高频不会把设备占满；取帧连续失败会自动退避。
 *
 * 这是 Cadence：体力任务和认界面任务共用它，所以总是同时到期、一次取帧两边都用。
 * 纯 Java，没有 android 依赖，自检里有完整的时间线模拟。
 */
public final class StaminaFlow implements VisionHub.Listener {

    /** 界面 id（和默认界面库里的一致） */
    public static final String ENTRY = "entry", FORM = "form", RESULT = "result", BATTLE = "battle";

    public enum Phase {
        FIND("找界面"), ENTRY("委托界面"), FORM("编队界面"), BATTLE("战斗中"),
        RESULT("结算界面"), RETURN("等原初之流条"), WATCH("刚看到原初之流条"), STEADY("读数稳定");

        public final String label;
        Phase(String label) { this.label = label; }
    }

    /** 预计的下一个恢复点还有多久（毫秒）；不知道（还没校准 / 已满）返回 -1 */
    public interface TickHint {
        long msToNextTick(long now);
    }

    // ---- 节奏参数（毫秒）
    public static final long HIGH_MS = 1000;
    public static final long MID_MS = 3000;
    public static final long FIND_START_MS = 2000, FIND_MAX_MS = 8000;
    public static final long BATTLE_MS = 8000;
    public static final long STEADY_MS = 10000;
    public static final long TICK_MS = 1500, TICK_BEFORE_MS = 5000, TICK_AFTER_MS = 8000;
    /** 进入委托 / 编队 / 结算界面后，高频持续多久（之后降到 MID_MS，免得人停在这个界面发呆也一直高频） */
    public static final long HOLD_MS = 25000;
    /** 离开某个界面后，多久内还不到体力条也不到别的界面，就当作走远了 */
    public static final long LINGER_MS = 20000;
    public static final long RETURN_TIMEOUT_MS = 45000;
    public static final long BATTLE_MAX_MS = 15 * 60000L;
    public static final double MAX_DUTY = 0.45;
    /** 读数连续这么多次一样，才算稳定 */
    public static final int RETURN_STEADY_AFTER = 2, WATCH_STEADY_AFTER = 3;

    private Phase phase = Phase.FIND;
    private long since;                 // 进入当前阶段的时刻
    private long lastSceneAt;           // 最近一次认出任一界面的时刻
    private int hudStreak, hudMiss, findMiss, failStreak;
    private double costEwma;
    private long tickTarget;            // 预计的恢复点（0 = 没有）
    private long lastNow;
    private String lastScene = "";

    private TickHint tickHint;

    private final Cadence cadence = new Cadence() {
        @Override public void reset() { StaminaFlow.this.reset(); }
        @Override public void report(boolean hit, boolean changed, long costMs) { /* 成本在 onRuns 里按整次取帧统计 */ }
        @Override public void captureFailed() { StaminaFlow.this.captureFailed(); }
        @Override public long delayMs(long now) { return StaminaFlow.this.delayMs(now); }
        @Override public String mode() { return StaminaFlow.this.mode(); }
    };

    /** 给 VisionTask 用的节奏对象（体力任务和认界面任务共用同一个） */
    public Cadence cadence() {
        return cadence;
    }

    public synchronized void setTickHint(TickHint h) {
        tickHint = h;
    }

    // ------------------------------------------------------------ 输入

    @Override public void onRuns(List<VisionHub.Run> runs, long now) {
        boolean sceneRan = false, hudRan = false, hud = false, changed = false;
        String scene = null;
        long cost = 0;
        for (VisionHub.Run r : runs) {
            cost += r.costMs;
            if (SceneTask.ID.equals(r.task.id())) {
                sceneRan = true;
                scene = r.outcome.hit ? r.outcome.tag : null;
            } else if ("stamina".equals(r.task.id())) {
                hudRan = true;
                hud = r.outcome.hit;
                changed = r.outcome.changed;
            }
        }
        observe(sceneRan, scene, hudRan, hud, changed, cost, now);
    }

    /**
     * 一次取帧的结果。
     * @param scene 认出的界面 id；没认出 / 没跑认界面任务 = null
     * @param hud   体力条这次读到了（读出数字，被校验器丢弃也算看到）
     * @param changed 读数和上一次不一样
     * @param costMs 这次取帧 + 所有任务的总耗时
     */
    public synchronized void observe(boolean sceneRan, String scene, boolean hudRan, boolean hud,
                                     boolean changed, long costMs, long now) {
        if (costMs > 0) costEwma = costEwma == 0 ? costMs : costEwma * 0.7 + costMs * 0.3;
        failStreak = 0;
        lastNow = now;
        if (hudRan) {
            if (hud) { hudStreak = changed ? 0 : hudStreak + 1; hudMiss = 0; }
            else { hudMiss++; hudStreak = 0; }
        }
        String sc = sceneRan ? scene : null;
        lastScene = sc == null ? "" : sc;
        if (sc != null) lastSceneAt = now;
        if (changed) tickTarget = 0;                // 读数变了：恢复点已经踩到，旧的预计作废

        if (BATTLE.equals(sc)) { go(Phase.BATTLE, now); return; }
        if (RESULT.equals(sc)) { go(Phase.RESULT, now); return; }
        if (FORM.equals(sc)) { go(Phase.FORM, now); return; }
        if (ENTRY.equals(sc)) { go(Phase.ENTRY, now); return; }

        boolean seeHud = hudRan && hud;
        switch (phase) {
            case FIND:
                if (seeHud) go(Phase.WATCH, now);
                else findMiss++;
                break;
            case ENTRY:                             // 离开了委托主界面
                if (seeHud) go(Phase.WATCH, now);
                else if (now - lastSceneAt > LINGER_MS) go(Phase.FIND, now);
                break;
            case FORM:                              // 离开了编队界面：体力条没了 = 进战斗；体力条还在 = 退回去了
                if (seeHud) go(Phase.WATCH, now);
                else if (hudRan) go(Phase.BATTLE, now);
                break;
            case BATTLE:
                if (seeHud) go(Phase.RETURN, now);
                else if (now - since > BATTLE_MAX_MS) go(Phase.FIND, now);
                break;
            case RESULT:                            // 弹窗关了
                go(Phase.RETURN, now);
                break;
            case RETURN:
                if (seeHud && hudStreak >= RETURN_STEADY_AFTER) go(Phase.STEADY, now);
                else if (now - since > RETURN_TIMEOUT_MS) go(Phase.FIND, now);
                break;
            case WATCH:
                if (seeHud && hudStreak >= WATCH_STEADY_AFTER) go(Phase.STEADY, now);
                else if (hudRan && !hud && hudMiss >= 3) go(Phase.FIND, now);
                break;
            case STEADY:
                if (seeHud && changed) go(Phase.WATCH, now);     // 读数变了：多看几次，确认新值
                else if (hudRan && !hud && hudMiss >= 2) go(Phase.FIND, now);
                break;
            default:
                break;
        }
    }

    private void go(Phase p, long now) {
        if (p == phase) return;
        phase = p;
        since = now;
        findMiss = 0;
        if (p != Phase.STEADY) tickTarget = 0;
        if (p == Phase.WATCH || p == Phase.RETURN || p == Phase.STEADY) { /* hudStreak 保留：已经连续读到的次数照算 */ }
    }

    synchronized void reset() {
        phase = Phase.FIND;
        since = lastNow;
        lastSceneAt = 0;
        hudStreak = 0; hudMiss = 0; findMiss = 0; failStreak = 0;
        tickTarget = 0;
        lastScene = "";
    }

    synchronized void captureFailed() {
        failStreak++;
    }

    // ------------------------------------------------------------ 输出

    public synchronized Phase phase() {
        return phase;
    }

    /** 最近一次认出的界面 id（没认出是空串） */
    public synchronized String scene() {
        return lastScene;
    }

    /** 下一次取帧的间隔（毫秒） */
    public synchronized long delayMs(long now) {
        long d;
        switch (phase) {
            case ENTRY:
            case FORM:
            case RESULT:
                d = now - since <= HOLD_MS ? HIGH_MS : MID_MS;
                break;
            case RETURN:
            case WATCH:
                d = HIGH_MS;
                break;
            case BATTLE:
                d = BATTLE_MS;
                break;
            case STEADY:
                d = steadyDelay(now);
                break;
            default:
                d = Math.min(FIND_MAX_MS, FIND_START_MS << Math.min(2, findMiss / 2));
                break;
        }
        if (costEwma > 0) d = Math.max(d, Math.min(60000L, (long) (costEwma / MAX_DUTY)));
        if (failStreak > 0) d = Math.min(30000L, d << Math.min(3, failStreak));
        return d;
    }

    private long steadyDelay(long now) {
        long d = STEADY_MS;
        if (tickHint == null || hudMiss > 0) return d;
        if (tickTarget != 0 && now > tickTarget + TICK_AFTER_MS) tickTarget = 0;     // 窗口过了读数还没变：预测不准，放弃这一次
        if (tickTarget == 0) {
            long ms = tickHint.msToNextTick(now);
            if (ms >= 0 && ms <= 2 * STEADY_MS) tickTarget = now + ms;
        }
        if (tickTarget != 0) {
            long toStart = tickTarget - TICK_BEFORE_MS - now;
            if (toStart > 0) d = Math.min(d, Math.max(HIGH_MS, toStart));            // 睡到窗口开始
            else d = TICK_MS;                                                        // 在窗口里
        }
        return d;
    }

    /** 当前节奏的名字：高频 / 中频 / 低频 + 阶段 */
    public synchronized String mode() {
        switch (phase) {
            case FIND:
                return "找界面";
            case BATTLE:
                return "低频·" + phase.label;
            case STEADY:
                return tickTarget != 0 && lastNow >= tickTarget - TICK_BEFORE_MS ? "加密·等恢复点" : "低频·" + phase.label;
            case ENTRY:
            case FORM:
            case RESULT:
                return (lastNow - since <= HOLD_MS ? "高频·" : "中频·") + phase.label;
            default:
                return "高频·" + phase.label;
        }
    }

    /** 给界面显示的一句话 */
    public synchronized String describe(long now) {
        return "节奏：" + mode() + "（每 " + String.format("%.1f", delayMs(now) / 1000.0) + " 秒）";
    }
}
