package com.azp.defog.stamina;

/** 恢复推算：当前值、下一点倒计时、回满时间。 */
public final class StaminaMath {

    private StaminaMath() { }

    /** 推算到 now 时刻的当前值；超上限时不恢复。 */
    public static int estimate(StaminaState st, long now) {
        if (!st.hasValue()) return 0;
        int cap = st.cap();
        if (st.value >= cap) return st.value;                 // 已满 / 超出：暂停恢复
        if (!Stamina.hasRecovery(st.kind)) return st.value;   // 周更资源不自然恢复
        long dt = Math.max(0, now - st.time);
        long add = dt / Stamina.POINT_MS;
        return (int) Math.min(cap, (long) st.value + add);
    }

    /** 距离下一点恢复还有多久（毫秒）；不会恢复时返回 -1。 */
    public static long nextPointIn(StaminaState st, long now) {
        if (!st.hasValue() || !Stamina.hasRecovery(st.kind)) return -1;
        if (estimate(st, now) >= st.cap()) return -1;
        long dt = Math.max(0, now - st.time);
        return Stamina.POINT_MS - (dt % Stamina.POINT_MS);
    }

    /** 距离回满还有多久；已满或超出返回 0，不会恢复返回 -1。 */
    public static long fullIn(StaminaState st, long now) {
        if (!st.hasValue() || !Stamina.hasRecovery(st.kind)) return -1;
        int cur = estimate(st, now);
        int cap = st.cap();
        if (cur >= cap) return 0;
        long first = nextPointIn(st, now);
        return first + (long) (cap - cur - 1) * Stamina.POINT_MS;
    }

    public static String mmss(long ms) {
        if (ms < 0) return "--";
        long s = ms / 1000;
        return String.format("%d:%02d", s / 60, s % 60);
    }

    public static String hhmm(long ms) {
        if (ms < 0) return "--";
        long m = ms / 60000;
        if (m < 60) return m + " 分钟";
        return (m / 60) + " 小时 " + (m % 60) + " 分";
    }
}
