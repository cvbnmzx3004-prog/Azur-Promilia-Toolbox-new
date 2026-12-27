package com.azp.defog.vision;

/** 一个识别任务跑完一次的结果。取帧那一层靠它决定「要不要留证据、下一次多久以后」。 */
public final class Outcome {

    /** 找到了想找的东西（体力条看得见、读出了数字…）。没找到 = 当前画面不是目标界面或认不出 */
    public final boolean hit;
    /** 内容和上一次相比有变化（读数变了、位置动了）。有变化时识别会暂时保持高频，便于抓准变化的时刻 */
    public final boolean changed;
    /** 给人看的一句话，写进取帧记录和界面；null = 没什么可说 */
    public final String text;
    /** 值得留一张图当证据（没找到、或找到了但结果可疑）。取帧层据此决定存不存图，正常的稳定读数不用每次都存 */
    public final boolean evidence;
    /** 任务自己定义的标签（识别界面的任务用它放「认出的是哪个界面」）；没有就是 null */
    public final String tag;

    private Outcome(boolean hit, boolean changed, String text, boolean evidence, String tag) {
        this.hit = hit; this.changed = changed; this.text = text; this.evidence = evidence; this.tag = tag;
    }

    /** 带上标签的副本 */
    public Outcome withTag(String t) {
        return new Outcome(hit, changed, text, evidence, t);
    }

    /** 正常读到 */
    public static Outcome found(String text, boolean changed) {
        return new Outcome(true, changed, text, false, null);
    }

    /** 目标在，但结果有疑点（读出来了却被规则丢弃）：节奏不退避，但留一张图方便排查 */
    public static Outcome odd(String text, boolean changed) {
        return new Outcome(true, changed, text, true, null);
    }

    /** 没找到 / 认不出 / 出错 */
    public static Outcome miss(String text) {
        return new Outcome(false, false, text, true, null);
    }

    /** 没有目标，但这是正常情况（「现在不在任何已知界面」不是故障）：不留证据图、不算失败 */
    public static Outcome none(String text) {
        return new Outcome(false, false, text, false, null);
    }
}
