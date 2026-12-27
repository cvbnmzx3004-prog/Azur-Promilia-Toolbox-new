package com.azp.defog.stamina;

import java.util.Calendar;

/**
 * 读数校验：判断一次读数能不能被规则解释。
 * 顺序：跨周重置 → 连续跟踪（原初之流）→ 增加（外部来源）→ 消耗档位（±1 点容忍恢复抖动）→ 否则丢弃。
 *
 * 1.3.0012 起，原初之流有「恢复点校准」：
 *   1.3.0011 每接受一次读数都把读数时间改成「现在」。自动监测每几秒读一次，锚点就一直被往后推，
 *   「下一点」永远显示约 6:00，每次自然恢复 +1 还会被当成「外部增加」、读数一直待确认。
 *   现在读数与推算一致时锚点原地不动；亲眼看到读数 +1（两次读数挨得够近）时，
 *   把锚点校准到那一刻（取两次读数的中点），之后的倒计时才是真的。
 */
public final class StaminaValidator {

    public static final int REJECT = -1;
    public static final int ACCEPT = 0;      // 正常（恢复或未变）
    public static final int CONSUME = 1;     // 正常消耗
    public static final int RESET = 2;       // 周重置
    public static final int EXTERNAL = 3;    // 外部增加（吃药 / 周常奖励）
    public static final int FORCED = 4;      // 手动录入与规则对不上：照录，标「待确认」（不由 offer 返回，StaminaTracker.enter 使用）

    /** 两次读数相隔不超过这个时间，才能断定「恢复点就发生在这两次之间」 */
    public static final long PIN_MS = 35 * 1000L;
    /** 模型预测的恢复点刚过去这么久、屏幕上还没变：当作时钟抖动，不算相位漂移 */
    public static final long GRACE_MS = 20 * 1000L;

    public static final class Result {
        public final int code;
        public final String reason;
        public Result(int code, String reason) { this.code = code; this.reason = reason; }
        public boolean ok() { return code != REJECT; }
        public String text() {
            switch (code) {
                case ACCEPT: return "已更新";
                case CONSUME: return "已记录消耗";
                case RESET: return "已记录周重置";
                case EXTERNAL: return "已记录增加（外部来源）";
                case FORCED: return "已记录（与规则对不上，标为待确认）";
                default: return "丢弃：" + reason;
            }
        }
    }

    private StaminaValidator() { }

    /** 本周起点：最近一个周一 04:00（1.3H 修正：周一 04:00 之前要回退整 7 天，不能只退 1 天） */
    public static long weekStart(long t) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        c.set(Calendar.HOUR_OF_DAY, 4);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        int dow = c.get(Calendar.DAY_OF_WEEK);                  // 周一 = 2
        int back = (dow + 5) % 7;                               // 周一 → 0
        c.add(Calendar.DAY_OF_MONTH, -back);
        // 只有「周一 04:00 之前」这一小段会落到未来，回退整周
        if (c.getTimeInMillis() > t) c.add(Calendar.DAY_OF_MONTH, -7);
        return c.getTimeInMillis();
    }

    /** 提交一次读数；通过时直接更新 st（包括「最近一次读数」seen / obs）。 */
    public static Result offer(StaminaState st, int value, long now) {
        Result r = core(st, value, now);
        if (r.ok()) {
            st.seen = now;
            st.obs = value;
        }
        return r;
    }

    private static Result core(StaminaState st, int value, long now) {
        if (value < 0 || value > Stamina.HARD_MAX[st.kind]) {
            return new Result(REJECT, "数值超出合理范围");
        }

        // 1) 先处理跨周
        if (Stamina.hasWeeklyReset(st.kind) && st.hasValue() && weekStart(now) > weekStart(st.time)) {
            int expected = expectedAfterReset(st);
            st.value = expected;
            st.time = weekStart(now);
            st.trusted = false;
            if (value == expected) return new Result(RESET, "");
            // 不是期望值，继续按常规判定（可能是周常奖励叠加）
        }

        if (!st.hasValue()) {
            st.value = value; st.time = now; st.trusted = true; st.phase = false;
            return new Result(ACCEPT, "");
        }

        int exp = StaminaMath.estimate(st, now);

        // 2) 带自然恢复的资源：连续跟踪（与推算一致 / 差一个恢复点 / 刚好看到 +1）
        if (Stamina.hasRecovery(st.kind)) {
            Result r = track(st, value, exp, now);
            if (r != null) return r;
        }

        // 3) 增加
        if (value > exp) {
            int inc = value - exp;
            if (st.kind == Stamina.KEY && (inc % 5 == 0 || value > st.cap())) {   // 周常奖励成组；晶钥石显示能超过上限（如 12/10），超上限的读数直接采纳
                st.value = value; st.time = now; st.trusted = true;
                return new Result(EXTERNAL, "");
            }
            if (st.kind == Stamina.PRIMORDIAL) {                   // 吃药等
                keepGrid(st, value, now, exp);
                st.trusted = false;
                return new Result(EXTERNAL, "");
            }
            return new Result(REJECT, "增加 " + inc + " 不符合规则");
        }

        // 4) 不增：按消耗档位判定
        int used = exp - value;
        if (!Stamina.hasRecovery(st.kind) && used <= 1) {           // 周更资源：读数没变（或差 1，容忍）
            st.value = value; st.time = now;
            return new Result(ACCEPT, "");
        }
        if (Stamina.isCost(st.kind, used)) {                        // 恰好是一个消耗档位：恢复点的节拍不受影响
            keepGrid(st, value, now, exp);
            st.trusted = true;
            return new Result(CONSUME, "");
        }
        // 恢复点正好卡在消耗前后：差 ±1 点，节拍对不上了，按「现在」重新起算
        if (Stamina.hasRecovery(st.kind) && (Stamina.isCost(st.kind, used - 1) || Stamina.isCost(st.kind, used + 1))) {
            st.value = value; st.time = now; st.phase = false; st.trusted = true;
            return new Result(CONSUME, "");
        }
        return new Result(REJECT, "减少 " + used + " 不在档位内");
    }

    /**
     * 原初之流的连续跟踪。返回 null = 这次读数不属于「正常恢复」，交给后面的增加 / 消耗判定。
     *
     * 判断依据是读数与「按锚点推算的当前值 exp」的差：
     *   · 刚好 +1 且上次读数很近 → 亲眼看到恢复点：把锚点校准到两次读数的中点；
     *   · 等于 exp → 一致，锚点原地不动（倒计时才能往下走）；
     *   · exp + 1 → 屏幕比推算早一个恢复点：锚点跟着屏幕走（距推算的恢复点不到宽限时间则节拍仍算准）；
     *   · exp − 1 → 屏幕比推算晚一个恢复点：刚过预测点不久算抖动，否则说明锚点偏早，重新起算。
     */
    private static Result track(StaminaState st, int value, int exp, long now) {
        int cap = st.cap();
        boolean near = st.seen > 0 && now - st.seen <= PIN_MS;

        // 亲眼看到 +1：不管推算怎么说，这一刻最准
        if (near && value == st.obs + 1 && value <= cap && Math.abs(value - exp) <= 1) {
            pin(st, value, now);
            return new Result(ACCEPT, "");
        }
        if (value == exp) {
            return new Result(ACCEPT, "");
        }
        if (value == exp + 1 && value <= cap) {
            // 屏幕比推算早一个恢复点，但没亲眼看到跳变（隔了很久才读到）。
            // 推算的下一个恢复点就在宽限时间之内：只是锚点有几秒误差，节拍还在；否则节拍对不上了。
            boolean grid = false;
            if (st.phase && st.value < cap) {
                long n = (now - st.time) / Stamina.POINT_MS;
                grid = st.time + (n + 1) * Stamina.POINT_MS - now <= GRACE_MS;
            }
            st.value = value; st.time = now; st.phase = grid;
            return new Result(ACCEPT, "");
        }
        if (value == exp - 1) {
            if (st.phase && st.value < cap) {
                long n = (now - st.time) / Stamina.POINT_MS;
                long lastBoundary = st.time + n * Stamina.POINT_MS;
                if (n >= 1 && now - lastBoundary <= GRACE_MS) {
                    return new Result(ACCEPT, "");                  // 刚过预测点，屏幕还没跳：时钟抖动
                }
            }
            st.value = value; st.time = now; st.phase = false;
            return new Result(ACCEPT, "");
        }
        return null;
    }

    /** 恢复点校准：恢复点就在「上次读数」和「这次读数」之间，取中点，误差不超过间隔的一半 */
    private static void pin(StaminaState st, int value, long now) {
        long mid = st.seen > 0 ? st.seen + (now - st.seen) / 2 : now;
        st.value = value;
        st.time = mid;
        st.phase = true;
        st.trusted = true;
    }

    /**
     * 消耗 / 外部增加之后重新设锚点：恢复点的节拍不受这些事件影响，所以已经校准过、且之前没满的话，
     * 锚点落在「最近一个恢复点」上，节拍保持；否则按现在起算，节拍未知。
     */
    private static void keepGrid(StaminaState st, int value, long now, int expBefore) {
        if (st.phase && Stamina.hasRecovery(st.kind) && st.value < st.cap() && expBefore < st.cap()) {
            long n = Math.max(0, (now - st.time) / Stamina.POINT_MS);
            st.time = st.time + n * Stamina.POINT_MS;
        } else {
            st.time = now;
            st.phase = false;
        }
        st.value = value;
    }

    /** 周重置后的期望值 */
    public static int expectedAfterReset(StaminaState st) {
        int cap = st.cap();
        if (st.kind == Stamina.KEY) {
            return st.value < cap ? st.value + 5 : st.value;   // 低于上限才 +5
        }
        return cap;                                            // 异辉：回满
    }
}