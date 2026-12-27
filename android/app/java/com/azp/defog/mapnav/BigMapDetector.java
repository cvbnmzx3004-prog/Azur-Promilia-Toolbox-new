package com.azp.defog.mapnav;

import com.azp.defog.vision.Frame;

/**
 * 认「现在是不是打开了游戏的冒险地图（大地图）」。
 *
 * 线索：大地图画面四周有一圈固定的米色边框（实测 5 张大地图截图 + 视频里 70 多张大地图画面，边框最外几个像素
 * 颜色都是同一个值 ≈ (176,161,123)，和地图内容、缩放、位置都无关）；游戏本体、别的界面没有这样的框。
 * 只看缩略图（SceneGrid 用的 400 宽那张）最外一圈的点：上下左右四条边上有多大比例的点是这个颜色。
 * 边框的粗细随屏幕高度缩放（约 0.55% 屏高），缩略图的点取在每个 step×step 小块的中心（≈ 屏宽 / 800），总是落在框里。
 *
 * 这只是「很可能是大地图」的便宜预检（零成本，不用额外取帧）；真正确认靠 BigMapAligner 在底图上对得上，
 * 对不上就什么都不做，所以这里宁可多判几次也不会乱写位置。
 * 浮窗盖住的部分（masks）不参与统计。纯 Java，没有 android 依赖。
 */
public final class BigMapDetector {

    private BigMapDetector() { }

    /** 边框颜色与容差（每通道） */
    public static final int REF_R = 176, REF_G = 161, REF_B = 123, TOL = 22;
    /** 判定门槛：四边平均占比、最差一边的占比 */
    public static final double MEAN_MIN = 0.60, EDGE_MIN = 0.45;

    public static final class Reading {
        public final boolean yes;
        public final double mean, min;
        public final int edges;
        Reading(boolean yes, double mean, double min, int edges) {
            this.yes = yes; this.mean = mean; this.min = min; this.edges = edges;
        }
        @Override public String toString() {
            return String.format("边框 平均 %.2f 最差 %.2f（%d 边）→ %s", mean, min, edges, yes ? "像大地图" : "不是");
        }
    }

    static boolean isFrameColor(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return Math.abs(r - REF_R) <= TOL && Math.abs(g - REF_G) <= TOL && Math.abs(b - REF_B) <= TOL;
    }

    private static boolean masked(float[][] masks, double fx, double fy) {
        if (masks == null) return false;
        for (float[] m : masks) {
            if (m == null || m.length < 4) continue;
            if (fx >= m[0] && fx <= m[2] && fy >= m[1] && fy <= m[3]) return true;
        }
        return false;
    }

    /** small = 缩略图（w/h 是缩略图自己的尺寸）。masks 是占屏幕宽高比例的矩形，可为 null */
    public static Reading read(Frame small, float[][] masks) {
        if (small == null || small.px == null || small.w < 16 || small.h < 16 || small.px.length < small.w * small.h) {
            return new Reading(false, 0, 0, 0);
        }
        int w = small.w, h = small.h;
        double sum = 0, min = 1;
        int edges = 0;
        for (int e = 0; e < 4; e++) {
            int n = e < 2 ? w : h, ok = 0, used = 0;
            for (int i = 0; i < n; i++) {
                int x = e == 0 || e == 1 ? i : (e == 2 ? 0 : w - 1);
                int y = e == 2 || e == 3 ? i : (e == 0 ? 0 : h - 1);
                if (masked(masks, (x + 0.5) / w, (y + 0.5) / h)) continue;
                used++;
                if (isFrameColor(small.px[y * w + x])) ok++;
            }
            if (used < n * 0.4) continue;          // 这一边大半被盖住：不下结论，不算进去
            double fr = ok / (double) used;
            sum += fr; min = Math.min(min, fr); edges++;
        }
        if (edges < 3) return new Reading(false, 0, 0, edges);
        double mean = sum / edges;
        return new Reading(mean >= MEAN_MIN && min >= EDGE_MIN, mean, min, edges);
    }
}
