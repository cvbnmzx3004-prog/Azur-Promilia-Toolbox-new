package com.azp.defog.mapnav;

/**
 * 换日（每天 04:00）时迷雾怎么办，由用户选：
 *   AUTO  自动换新：清空，从新的一天重新开始（原来的行为，默认）；
 *   KEEP  保留：不清空，只把「今天」记成新的一天，迷雾一直累积，直到用户手动重置；
 *   ASK   问我：先保留着，等用户在地图上点「换新」或「保留」。
 * 这里只做「该怎么办」的判断，不碰迷雾本身，所以能在电脑上自检。纯 Java。
 */
public final class DayRoll {

    private DayRoll() { }

    public static final int AUTO = 0, KEEP = 1, ASK = 2;
    public static final String[] NAMES = {"自动换新", "保留", "问我"};
    public static final String[] HINTS = {"每天 04:00 清空", "不清空，手动重置", "新的一天先问我"};

    public enum Act {
        /** 还是同一天，什么都不用做 */
        NONE,
        /** 清空迷雾，换成新的一天 */
        CLEAR,
        /** 不清空，只把迷雾记成新的一天 */
        ADOPT,
        /** 先保留，等用户选（只在第一次发现换日时返回一次） */
        PENDING
    }

    public static int sanitize(int policy) {
        return policy < AUTO || policy > ASK ? AUTO : policy;
    }

    /**
     * @param policy      AUTO / KEEP / ASK
     * @param fogDay      迷雾上记着的日编号
     * @param today       现在的日编号（FogMap.dayKey(...)）
     * @param pendingDay  已经在等用户选择的那一天（没有就传 Long.MIN_VALUE）
     */
    public static Act decide(int policy, long fogDay, long today, long pendingDay) {
        if (today == fogDay) return Act.NONE;
        switch (sanitize(policy)) {
            case KEEP: return Act.ADOPT;
            case ASK: return pendingDay == today ? Act.NONE : Act.PENDING;
            default: return Act.CLEAR;
        }
    }
}
