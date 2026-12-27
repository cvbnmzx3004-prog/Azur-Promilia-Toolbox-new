package com.azp.defog.vision;

/**
 * 自适应节奏：决定一个识别任务「下一次多久以后再跑」。
 *
 * 高频不等于一直高频。体力每 6 分钟才变 1 点，没必要每 3 秒都认一遍；
 * 反过来，刚发生变化、或者找不到目标时，节奏该跟着变：
 *   · 快（fastMs）   刚开始、或刚发生变化：多看几次，抓准变化的时刻；
 *   · 稳（steadyMs） 连续 steadyAfter 次读到且没变化：放慢；
 *   · 待机           连续 idleAfter 次找不到目标（不在主界面、战斗中、过场…）：指数退避，最慢 idleMaxMs；
 *   · 限流           无论哪种节奏，间隔 ≥ 平均耗时 ÷ maxDuty，保证这个任务占的时间比例有上限。
 * 纯 Java，没有 android 依赖。
 */
public final class Pacer implements Cadence {

    public final long fastMs, steadyMs, idleMaxMs;
    public final double maxDuty;
    public final int steadyAfter, idleAfter;

    /** 限流后的间隔上限：耗时异常大时也别慢到一分钟以上 */
    private static final long THROTTLE_CAP_MS = 60000;

    private int hits;           // 连续「读到且没变化」的次数
    private int misses;         // 连续找不到的次数
    private double costEwma;    // 单次耗时（含取帧均摊）的滑动平均

    public Pacer(long fastMs, long steadyMs, long idleMaxMs, double maxDuty, int steadyAfter, int idleAfter) {
        this.fastMs = fastMs;
        this.steadyMs = Math.max(fastMs, steadyMs);
        this.idleMaxMs = Math.max(this.steadyMs, idleMaxMs);
        this.maxDuty = maxDuty;
        this.steadyAfter = steadyAfter;
        this.idleAfter = idleAfter;
    }

    /** 回到游戏、重新开始监测时调用：从快节奏重新开始，耗时统计保留 */
    @Override public void reset() {
        hits = 0;
        misses = 0;
    }

    /** 一次执行之后调用。costMs = 这次的识别耗时 + 取帧耗时的均摊 */
    @Override public void report(boolean hit, boolean changed, long costMs) {
        costEwma = costEwma == 0 ? costMs : costEwma * 0.7 + costMs * 0.3;
        if (!hit) {
            misses++;
            hits = 0;
        } else {
            misses = 0;
            hits = changed ? 0 : hits + 1;
        }
    }

    @Override public void captureFailed() {
        report(false, false, 0);
    }

    /** Cadence 接口：Pacer 的节奏和时刻无关 */
    @Override public long delayMs(long now) {
        return delayMs();
    }

    /** 下一次的间隔（毫秒） */
    public long delayMs() {
        long d;
        if (misses >= idleAfter) {
            int k = Math.min(6, misses - idleAfter + 1);       // 1, 2, 3… → 2×, 4×, 8×…
            d = Math.min(idleMaxMs, fastMs << k);
        } else if (hits >= steadyAfter) {
            d = steadyMs;
        } else {
            d = fastMs;
        }
        if (maxDuty > 0 && costEwma > 0) {
            long byCost = (long) (costEwma / maxDuty);
            d = Math.max(d, Math.min(THROTTLE_CAP_MS, byCost));
        }
        return d;
    }

    /** 当前节奏，给界面和记录用 */
    @Override public String mode() {
        if (misses >= idleAfter) return "待机";
        if (hits >= steadyAfter) return "稳";
        return "快";
    }
}
