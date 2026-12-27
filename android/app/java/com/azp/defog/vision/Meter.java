package com.azp.defog.vision;

/**
 * 给一个识别任务计费：每次跑了多久、占了多少比例的时间。
 *
 * 「高频识别会不会拖慢游戏」不能凭感觉，要有数。占空比 = 本任务的耗时 ÷ 两次执行的间隔，
 * 取滑动平均；取帧那一层据此自动放慢（见 Pacer 的 maxDuty）。
 * 界面线程会读它，所以方法都是 synchronized。
 */
public final class Meter {

    private long count;
    private long totalMs;
    private long maxMs;
    private long lastMs;
    private double dutyEwma = -1;       // 占空比滑动平均（0~1）

    public synchronized void add(long costMs, long intervalMs) {
        count++;
        totalMs += costMs;
        lastMs = costMs;
        if (costMs > maxMs) maxMs = costMs;
        if (intervalMs > 0) {
            double d = Math.min(1.0, (double) costMs / intervalMs);
            dutyEwma = dutyEwma < 0 ? d : dutyEwma * 0.8 + d * 0.2;
        }
    }

    public synchronized void reset() {
        count = 0; totalMs = 0; maxMs = 0; lastMs = 0; dutyEwma = -1;
    }

    public synchronized long count() { return count; }

    public synchronized long avgMs() { return count == 0 ? 0 : totalMs / count; }

    public synchronized long maxMs() { return maxMs; }

    public synchronized long lastMs() { return lastMs; }

    /** 占空比（0~1）；还没有数据返回 0 */
    public synchronized double duty() { return dutyEwma < 0 ? 0 : dutyEwma; }

    public synchronized String summary() {
        if (count == 0) return "还没有执行过";
        return "共 " + count + " 次，平均 " + avgMs() + "ms，最大 " + maxMs
                + "ms，占用约 " + String.format("%.1f", duty() * 100) + "%";
    }
}
