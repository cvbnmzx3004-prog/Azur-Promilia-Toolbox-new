package com.azp.defog.vision;

/**
 * 一个识别任务 = 「看哪一块」＋「怎么认」＋「多久认一次」。
 *
 * 新增一个依赖画面识别的功能（地图定位、红点提示、战斗状态……）只需要：
 *   1. 写一个子类：声明 roi()、实现 run()，把结果交给自己的状态持有者（体力是 StaminaTracker）；
 *   2. 在 VisionRuntime 里 register 一下。
 * 取帧、前台判断、息屏暂停、节奏自适应、耗时统计、出错保护都由 VisionHub 统一处理，任务里不用管。
 *
 * 约定：
 *   · run() 在取帧线程（后台线程）上调用，必须只读 frame，不能留住 frame 或 frame.px；
 *   · 不要在 run() 里做 IO 和联网；要落盘的东西交给状态持有者，它只在内容变化时才写；
 *   · 抛异常没关系，VisionHub 会接住、记一次失败，任务自己不会被停掉。
 */
public abstract class VisionTask {

    private final Cadence cadence;

    /** 自己决定节奏就传 Pacer；跟着别的状态走就传共用的 Cadence（见 StaminaFlow） */
    protected VisionTask(Cadence cadence) {
        this.cadence = cadence;
    }

    /** 稳定的短名字，如 "stamina"，用于记录和统计 */
    public abstract String id();

    /** 给人看的名字，如 "原初之流" */
    public abstract String title();

    /** 需要整屏的哪一块；取帧时只取所有到期任务区域的外接矩形 */
    public abstract Roi roi();

    /**
     * 大于 0 = 这个任务只要「整屏的低分辨率缩略图」（宽度约这么多像素），不看原尺寸的细节。
     * 认界面、认大块颜色这类任务用它：取帧层只抽样几万个点，不会为它把整屏每个像素都转一遍。
     * 默认 0 = 按 roi() 取原尺寸。
     */
    public int sampleWidth() {
        return 0;
    }

    /** 便宜的预检（比如看某个固定点的颜色判断是不是目标界面）。返回 false 就不跑 run()，计一次「找不到」。 */
    public boolean gate(Frame frame) {
        return true;
    }

    /** 真正的识别。frame 已经按 roi() 裁好。 */
    public abstract Outcome run(Frame frame, long now) throws Exception;

    public final Cadence cadence() {
        return cadence;
    }
}
