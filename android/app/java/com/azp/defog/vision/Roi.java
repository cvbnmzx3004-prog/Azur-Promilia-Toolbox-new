package com.azp.defog.vision;

/**
 * 画面上的一块区域，用「占整屏的比例」表示：不同分辨率、横竖屏都能用，识别任务只要声明「我要看哪一块」。
 *
 * 纯 Java（不依赖 android.*），可以在电脑上直接跑自检，见 tools/selftest。
 */
public final class Roi {

    /** 整屏 */
    public static final Roi FULL = new Roi(0f, 0f, 1f, 1f, false);

    public final float l, t, w, h;      // 左、上、宽、高，都是 0~1 的比例
    public final boolean right;         // 靠右对齐：x = 整屏宽 - 区域宽（和旧版 FrameStore.cropStrip 的取整方式完全一致）

    private Roi(float l, float t, float w, float h, boolean right) {
        this.l = l; this.t = t; this.w = w; this.h = h; this.right = right;
    }

    public static Roi of(float l, float t, float w, float h) {
        return new Roi(l, t, w, h, false);
    }

    /** 右上角：宽 w、高 h（占整屏的比例），体力条带就是 topRight(0.30, 0.15) */
    public static Roi topRight(float w, float h) {
        return new Roi(0f, 0f, w, h, true);
    }

    /**
     * 换算成像素：{x, y, 宽, 高}。保证落在 srcW×srcH 之内、至少 1×1。
     * 靠右对齐时 x = srcW - (int)(srcW * w)，与 1.3.0011 的 cropStrip 一字不差，已验证过的识别结果不会因此变化。
     */
    public int[] rect(int srcW, int srcH) {
        int rw = Math.max(1, Math.min(srcW, (int) (srcW * w)));
        int rh = Math.max(1, Math.min(srcH, (int) (srcH * h)));
        int x = right ? srcW - rw : (int) (srcW * l);
        int y = (int) (srcH * t);
        x = Math.max(0, Math.min(x, srcW - rw));
        y = Math.max(0, Math.min(y, srcH - rh));
        return new int[]{x, y, rw, rh};
    }

    /** 若干个像素矩形的外接矩形（一次取帧要覆盖所有到期任务要看的区域） */
    public static int[] union(int[][] rects) {
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = 0, y1 = 0;
        for (int[] r : rects) {
            x0 = Math.min(x0, r[0]);
            y0 = Math.min(y0, r[1]);
            x1 = Math.max(x1, r[0] + r[2]);
            y1 = Math.max(y1, r[1] + r[3]);
        }
        return new int[]{x0, y0, x1 - x0, y1 - y0};
    }

    @Override public String toString() {
        return (right ? "右上" : "") + "[" + l + "," + t + " " + w + "×" + h + "]";
    }
}
