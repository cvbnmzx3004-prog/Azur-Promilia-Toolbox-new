package com.azp.defog.vision;

/**
 * 「下一次多久以后再跑」的决定者。
 *
 * 一个任务自己决定节奏时用 Pacer（快 → 稳 → 待机）；
 * 几个任务要跟着同一个外部状态走时（例如体力：委托界面高频、战斗中低频），共用一个实现了本接口的对象。
 * VisionHub 只认这个接口。纯 Java，没有 android 依赖。
 */
public interface Cadence {

    /** 回到游戏、重新开始监测时调用：从头开始 */
    void reset();

    /** 一次执行之后调用。costMs = 这次的识别耗时 + 取帧耗时的均摊 */
    void report(boolean hit, boolean changed, long costMs);

    /** 取帧本身失败了（没有画面可认）：节奏该退避，别每个周期都硬撞 */
    void captureFailed();

    /** 下一次的间隔（毫秒）。now 给「按时刻变化」的节奏用（例如临近恢复点时加密） */
    long delayMs(long now);

    /** 当前节奏的名字，给界面和记录用 */
    String mode();
}
