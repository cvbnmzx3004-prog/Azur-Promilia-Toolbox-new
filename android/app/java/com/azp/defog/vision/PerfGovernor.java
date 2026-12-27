package com.azp.defog.vision;

/**
 * 识别频率与手机性能的平衡：只管「放慢多少」，不管「识别什么」。
 *
 * 屏幕识别是工具在游戏旁边偷偷干的活，不能让游戏变卡、手机变烫。三个来源决定放慢多少：
 *   1. 手机状态：机身发热（Android 10+ 的热状态）、省电模式、电量低且没在充电；
 *   2. 用户的选择：省电 / 均衡 / 流畅 三档；
 *   3. 识别自己的耗时：单次识别越慢，间隔越长，保证「识别占用的时间」不超过一个比例（占空比）。
 * 倍率只会让间隔变长，不会比各任务自己的基础间隔更短（流畅档除外，最多快 20%）。
 * 纯 Java，没有 android 依赖；Android 侧的采样见 maplive/PerfSampler。
 */
public final class PerfGovernor {

    public static final int SAVE = 0, BALANCED = 1, SMOOTH = 2;

    private static final PerfGovernor SHARED = new PerfGovernor();

    public static PerfGovernor shared() { return SHARED; }

    private volatile double deviceMult = 1.0;
    private volatile int userMode = BALANCED;
    private volatile String reason = "";

    /** 机身热状态：0 无 1 轻微 2 中等 3 严重 4 危急 5 紧急 6 关机；-1 未知 */
    public static double thermalFactor(int thermal) {
        if (thermal <= 0) return 1.0;
        if (thermal == 1) return 1.25;
        if (thermal == 2) return 1.6;
        if (thermal == 3) return 2.5;
        return 5.0;
    }

    public static double userFactor(int mode) {
        return mode == SAVE ? 1.6 : mode == SMOOTH ? 0.8 : 1.0;
    }

    /** 手机状态的综合倍率（不含用户档位），封顶 8 */
    public static double deviceFactor(int thermal, boolean batterySaver, int batteryPct, boolean charging) {
        double m = thermalFactor(thermal);
        if (batterySaver) m *= 1.5;
        if (!charging && batteryPct >= 0) {
            if (batteryPct <= 5) m *= 2.0;
            else if (batteryPct <= 15) m *= 1.4;
        }
        return Math.min(8.0, m);
    }

    public void updateDevice(int thermal, boolean batterySaver, int batteryPct, boolean charging) {
        deviceMult = deviceFactor(thermal, batterySaver, batteryPct, charging);
        StringBuilder sb = new StringBuilder();
        if (thermal >= 1) sb.append("机身发热");
        if (batterySaver) sb.append(sb.length() > 0 ? "、" : "").append("省电模式");
        if (!charging && batteryPct >= 0 && batteryPct <= 15) sb.append(sb.length() > 0 ? "、" : "").append("电量低");
        reason = sb.toString();
    }

    public void setUserMode(int mode) { userMode = mode < SAVE || mode > SMOOTH ? BALANCED : mode; }

    public int userMode() { return userMode; }

    /** 间隔要乘的总倍率 */
    public double multiplier() { return Math.max(0.8, deviceMult * userFactor(userMode)); }

    /** 为什么在放慢（空 = 没有放慢）；给界面显示 */
    public String reason() {
        String r = reason;
        if (userMode == SAVE) r = r.isEmpty() ? "省电档" : r + "、省电档";
        return r;
    }

    public String modeName() { return userMode == SAVE ? "省电" : userMode == SMOOTH ? "流畅" : "均衡"; }

    /**
     * 最终间隔：基础间隔 × 倍率，再保证识别占用的时间比例不超过 maxDuty（耗时 / 间隔），最后封顶。
     * 例：单次识别 800 ms、maxDuty 0.35 → 间隔至少 2.3 秒。
     */
    public static long interval(long baseMs, double mult, double costMs, double maxDuty, long capMs) {
        double d = baseMs * mult;
        if (costMs > 0 && maxDuty > 0) d = Math.max(d, costMs / maxDuty);
        return (long) Math.min(Math.max(capMs, baseMs * mult), Math.max(1, d));
    }

    public long scale(long baseMs, double costMs, long capMs) {
        return interval(baseMs, multiplier(), costMs, 0.35, capMs);
    }
}
