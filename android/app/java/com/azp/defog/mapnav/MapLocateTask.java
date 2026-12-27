package com.azp.defog.mapnav;

import com.azp.defog.vision.Cadence;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.Outcome;
import com.azp.defog.vision.Roi;
import com.azp.defog.vision.VisionTask;

/**
 * 小地图定位任务：挂在现有识别框架上，和体力、认界面共用同一次取帧。
 *
 * 只在「有人需要」时才跑（执行书「没人看就不跑」）：由 Gate 决定——
 *   （地图页可见 或 全屏地图同步开着）且 游戏在前台 且 地图包已导入。
 * 这个任务只读画面，不碰游戏进程，不模拟点击。
 *
 * 定位器由 Source 提供：地图包导入 / 切换地图后可以随时换一张底图，不用重新注册任务。
 */
public final class MapLocateTask extends VisionTask {

    /** 现在要不要定位。由运行时实现，任务本身不管「谁需要」 */
    public interface Gate {
        boolean active();
    }

    /** 定位结果发布之后回调（Android 侧用它喂迷雾）；纯 Java 自检可以不实现 */
    public interface Source {
        Positioner locator();              // 还没导入地图包时返回 null
        LocationStore store();
        void afterFix(Fix fx, long now);
        /** 小地图认不出时：用箭头方向 + 速度做航位推算（返回 null 表示不推算） */
        default Fix deadReckon(Frame f, long now) { return null; }
        /** 连续找不到时问一句：要不要换张底图？（已经换了就返回新地图 id，没换返回 null） */
        default String suggestMap(Frame f, long now) { return null; }
    }

    private final Positioner locator;      // 固定定位器（自检 / 旧接口）
    private final LocationStore store;
    private final Source source;           // 可切换定位器的运行时
    private final Gate gate;
    private double lastX = Double.NaN, lastY = Double.NaN;
    private int misses;

    public MapLocateTask(Positioner locator, LocationStore store, Cadence cadence, Gate gate) {
        super(cadence);
        this.locator = locator; this.store = store; this.source = null; this.gate = gate;
    }

    public MapLocateTask(Source source, Cadence cadence, Gate gate) {
        super(cadence);
        this.locator = null; this.store = null; this.source = source; this.gate = gate;
    }

    @Override public String id() { return "maploc"; }

    @Override public String title() { return "小地图定位"; }

    @Override public Roi roi() { return MiniMapGeometry.roi(); }

    @Override public boolean gate(Frame frame) {
        return gate == null || gate.active();
    }

    @Override public Outcome run(Frame f, long now) {
        Positioner l = source != null ? source.locator() : locator;
        LocationStore st = source != null ? source.store() : store;
        if (l == null || st == null) {
            lastX = lastY = Double.NaN;
            return Outcome.none("还没有导入地图包");
        }
        Fix fx = l.update(f, now);
        boolean dr = false;
        if (fx.state != Fix.State.TRACKING && source != null) {
            Fix q = null;
            try { q = source.deadReckon(f, now); } catch (Throwable ignored) { }
            if (q != null) { fx = q; dr = true; }
        }
        st.publish(fx);
        if (source != null) {
            try { source.afterFix(fx, now); } catch (Throwable ignored) { }
        }
        if (fx.state == Fix.State.TRACKING) {
            misses = 0;
            boolean moved = Double.isNaN(lastX) || Math.hypot(fx.x - lastX, fx.y - lastY) > 0.5;
            lastX = fx.x; lastY = fx.y;
            return Outcome.found(String.format("%s %.0f,%.0f 可信 %.2f%s", dr ? "推算" : "定位", fx.worldX, fx.worldY, fx.conf,
                    dr ? "（无地标外推，等重新对上）" : (fx.global ? "（全图找回）" : "")), moved);
        }
        lastX = lastY = Double.NaN;
        misses++;
        if (fx.state == Fix.State.SEARCHING) return Outcome.none("定位暂时丢失：" + fx.note);
        return Outcome.none("定位丢失：" + fx.note);
    }
}
