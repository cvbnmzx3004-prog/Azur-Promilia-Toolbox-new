package com.azp.defog.mapnav;

/** 一次定位的结果（不可变）。位置单位是「底图像素」，要世界坐标用 worldX / worldY。 */
public final class Fix {

    public enum State {
        /** 稳定跟踪中 */
        TRACKING,
        /** 刚丢，位置是上一次的（陈旧），正在放大窗口 / 全图重找 */
        SEARCHING,
        /** 连续多次找不到：位置作废，覆盖记录必须断开（不能把「丢了」当成「站着不动」） */
        LOST
    }

    public final State state;
    public final double x, y;               // 底图像素；LOST 时是 NaN
    public final double worldX, worldY;     // 世界坐标；LOST 时是 NaN
    public final boolean stale;             // 位置是不是上一次的旧值
    public final boolean global;            // 这次是不是全图搜索得到的（刚传送 / 刚恢复）
    public final double score;              // 完整 ZNCC
    public final double scoreTrim;          // 截尾后的 ZNCC（排除图标、视野扇形）
    public final double margin;             // 与「另一个位置」的得分差；局部搜索里是 -1（不适用）
    public final double conf;               // 0~1 的综合可信度（暂行公式，阈值待 M0 用真实底图校准）
    public final long time;                 // 毫秒
    public final long costMs;               // 这次定位耗时
    public final String note;               // 给人看的一句话

    Fix(State state, double x, double y, double wx, double wy, boolean stale, boolean global,
        double score, double scoreTrim, double margin, double conf, long time, long costMs, String note) {
        this.state = state; this.x = x; this.y = y; this.worldX = wx; this.worldY = wy;
        this.stale = stale; this.global = global; this.score = score; this.scoreTrim = scoreTrim;
        this.margin = margin; this.conf = conf; this.time = time; this.costMs = costMs; this.note = note;
    }

    /** 给自检和回放工具造一个「跟踪中」的结果：位置直接用世界坐标，底图像素按 NaN 处理之外的字段给个固定值 */
    public static Fix at(double worldX, double worldY, double conf, long time) {
        return new Fix(State.TRACKING, worldX, worldY, worldX, worldY, false, false, 0.5, 0.9, 0.2, conf, time, 0, null);
    }

    /** 给航位推算 / 大地图校准用：带真实底图像素坐标与世界坐标、可信度与备注 */
    public static Fix predicted(double x, double y, double worldX, double worldY, double conf, long time, String note) {
        return new Fix(State.TRACKING, x, y, worldX, worldY, false, false, 0.2, 0.8, -1, conf, time, 0, note);
    }

    /** 给自检造一个「丢了」的结果 */
    public static Fix lost(long time) {
        return new Fix(State.LOST, Double.NaN, Double.NaN, Double.NaN, Double.NaN, false, false, -1, -1, -1, 0, time, 0, "丢了");
    }

    public boolean hasPosition() { return !Double.isNaN(x); }

    @Override public String toString() {
        return state + (hasPosition() ? String.format(" (%.1f,%.1f)", x, y) : "")
                + String.format(" 得分 %.3f/%.3f 可信 %.2f %dms", score, scoreTrim, conf, costMs)
                + (global ? " 全图" : "") + (stale ? " 陈旧" : "") + (note == null ? "" : " " + note);
    }
}
