package com.azp.defog.mapnav;

/**
 * 当前位置的持有者：定位任务写，覆盖层 / 浮窗 / 全屏页读。线程安全，只存最新一次结果，不落盘
 * （位置是瞬时量；要落盘的是覆盖位图和特殊体事件，那是后面的 CoverageStore）。
 */
public final class LocationStore {

    private volatile Fix last;
    private volatile Fix lastGood;      // 最近一次有位置的结果（TRACKING），LOST 以后也留着，供「上次在哪」使用
    private volatile long trackingSinceMs;

    /** 定位任务每跑一次调一次 */
    public synchronized void publish(Fix f) {
        Fix prev = last;
        last = f;
        if (f.state == Fix.State.TRACKING) {
            lastGood = f;
            if (prev == null || prev.state != Fix.State.TRACKING) trackingSinceMs = f.time;
        }
    }

    public Fix snapshot() { return last; }

    public Fix lastGood() { return lastGood; }

    /** 本次连续跟踪是从什么时候开始的；不在跟踪返回 -1。覆盖记录用它判断「这一段是连续的」 */
    public long trackingSince() {
        Fix f = last;
        return f != null && f.state == Fix.State.TRACKING ? trackingSinceMs : -1;
    }
}
