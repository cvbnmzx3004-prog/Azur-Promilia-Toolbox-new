package com.azp.defog.maplive;

import com.azp.defog.mapnav.BigMapWatch;
import com.azp.defog.vision.Cadence;
import com.azp.defog.vision.PerfGovernor;

/**
 * 大地图识别的节奏：没人看就挂起；平时 2 秒看一眼缩略图（和小地图任务共用取帧，错开的那几次才多一次取帧）；
 * 刚校准完（已锁定）后 3.5 秒，只为了知道「地图什么时候关」；校准中 / 重试等待中 1 秒。
 * 手机发热、省电、识别变慢时按 PerfGovernor 放慢。
 */
public final class BigMapCadence implements Cadence {

    private final MapRuntime rt;
    private double costEwma;

    public BigMapCadence(MapRuntime rt) { this.rt = rt; }

    @Override public void reset() { }

    @Override public void report(boolean hit, boolean changed, long costMs) {
        costEwma = costEwma == 0 ? costMs : costEwma * 0.7 + costMs * 0.3;
    }

    @Override public void captureFailed() { }

    @Override public long delayMs(long now) {
        if (!rt.active()) return 600000L;
        BigMapWatch.State s = rt.bigWatchState();
        long base;
        switch (s) {
            case ALIGNING: case RETRY_WAIT: base = 1000L; break;
            case LOCKED: case GIVEUP: base = 5000L; break;
            default: base = 2000L;
        }
        return PerfGovernor.shared().scale(base, costEwma, 10000L);
    }

    @Override public String mode() {
        if (!rt.active()) return "待机";
        return rt.bigWatchState().name();
    }
}
