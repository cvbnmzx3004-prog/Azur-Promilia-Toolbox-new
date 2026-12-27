package com.azp.defog.maplive;

import com.azp.defog.vision.Cadence;
import com.azp.defog.vision.PerfGovernor;

/**
 * 地图定位自己的节奏：没人看就挂起（wakeOne 唤醒）；移动中 0.25 秒，静止 0.6 秒、站久了 1.2 秒，找不到逐步放慢。
 * 在这个基础上：① 单次识别耗时占间隔的比例不超过 35%（旧版是 90%：识别要 800 ms 就几乎不歇）；
 * ② 快速移动（飞行）时占比放宽到 85%：screencap 路线一次取帧约 0.45 秒，按 55% 算实际要 0.8~1 秒才认一帧，
 *   飞得越快每帧走得越远，越容易跟丢；发热 / 省电时照样放慢；
 * ③ 手机发热 / 省电 / 用户选的「识别频率」档位，统一由 PerfGovernor 放大间隔。
 */
public final class MapRunCadence implements Cadence {

    private final MapRuntime rt;
    private int misses;
    private int stillRuns;
    private boolean changed = true;
    private double costEwma;

    public MapRunCadence(MapRuntime rt) { this.rt = rt; }

    @Override public void reset() { misses = 0; changed = true; stillRuns = 0; }

    @Override public void report(boolean hit, boolean changed, long costMs) {
        costEwma = costEwma == 0 ? costMs : costEwma * 0.7 + costMs * 0.3;
        if (hit) {
            misses = 0;
            this.changed = changed;
            stillRuns = changed ? 0 : stillRuns + 1;
        } else {
            misses++;
        }
    }

    @Override public void captureFailed() { misses++; }

    @Override public long delayMs(long now) {
        if (!rt.active()) return 600000L;       // 挂起：页面打开 / 回到游戏时 wakeOne 立刻叫醒
        rt.perfRefresh(now);
        long d;
        if (misses == 0) d = changed ? 250L : (stillRuns >= 6 ? 1200L : 600L);
        else d = Math.min(3000L, 300L + misses * 150L);      // 跟踪器靠连续帧累积，间隔拉太长反而更难找回
        // 地图同步是用户正在看的功能：发热 / 省电时最多放慢到 1.6 倍（省电档除外），并且把识别占空比放到 55%；
        // 识别引擎已经改成「局部先 1/3 分辨率找候选、再全分辨率精修」，单次耗时降了一个数量级，不用再靠拉长间隔来省电。
        PerfGovernor pg = PerfGovernor.shared();
        double m = pg.multiplier();
        if (pg.userMode() != PerfGovernor.SAVE) m = Math.min(m, 1.6);
        if (pg.userMode() == PerfGovernor.SMOOTH) m = Math.min(m, 0.9);
        return PerfGovernor.interval(d, m, costEwma, misses == 0 && changed && rt.fast() ? 0.85 : 0.55, 3000L);
    }

    @Override public String mode() {
        if (!rt.active()) return "待机";
        if (misses >= 3) return "退避";
        return changed ? "跟踪" : "静止";
    }
}
