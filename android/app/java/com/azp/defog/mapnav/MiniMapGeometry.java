package com.azp.defog.mapnav;

import com.azp.defog.vision.Roi;

/**
 * 小地图在屏幕上的几何：圆心、半径，单位是 u（= 屏幕高度 / 720，和浮窗设计里的 u 一致），
 * 所以不同分辨率下换算一次就行。
 *
 * 数值来自 OPPO PJU110（1612×720 逻辑画面，实录 2416×1080）上的实测：
 *   · 小地图是一个圆盘，圆盘外面还有一圈细环；圆盘边缘有一圈约 8u 的渐隐，渐隐区里混着游戏背景，不能用；
 *   · 圆盘正中是玩家箭头（约 11u 半径），箭头会盖住底下的地形，也不能用；
 *   · 小地图是「正北朝上」的：转镜头时地形不动，只有一个浅色视野扇形在转（见实录「原地旋转镜头」），
 *     所以匹配只需要平移，不需要搜旋转角。
 * 别的机型的 HUD 位置可能不同（刘海、安全区）：这些数字做成可替换的对象，M0 补测时按机型标定。
 */
public final class MiniMapGeometry {

    /**
     * 圆心（u，从屏幕左上角量起）。坐标约定：整数 = 像素中心（和 Plane 的下标一致）。
     * 默认值取自 32 帧里玩家箭头（金色）质心的平均：(196.85, 112.69)，标准差约 0.5 像素。
     */
    public final double cx, cy;
    /** 用于匹配的圆盘半径（u）：比渐隐区更靠里 */
    public final double matchR;
    /** 中心被玩家箭头盖住的半径（u） */
    public final double arrowR;
    /** 外环半径（u），只用来在界面上画示意，不参与匹配 */
    public final double ringR;

    public MiniMapGeometry(double cx, double cy, double matchR, double arrowR, double ringR) {
        this.cx = cx; this.cy = cy; this.matchR = matchR; this.arrowR = arrowR; this.ringR = ringR;
    }

    /** 高通半径（u）：匹配前先去掉半径这么大的方框平均，只留结构。5u 约等于小地图上一条路的宽度的两三倍 */
    public static final double HP_U = 5.0;

    /** OPPO PJU110 实测值 */
    public static final MiniMapGeometry DEFAULT = new MiniMapGeometry(197.0, 113.0, 58, 11, 76);

    /** 1 u 等于多少屏幕像素 */
    public static double unit(int srcH) {
        return srcH / 720.0;
    }

    /**
     * 取帧范围：左上角 22% 宽 × 36% 高。
     * 在 16:9（1280×720）到 21:9（1680×720）之间都能盖住整个圆盘（圆心 197.5u、半径 76u → 需要 273u × 191u）；
     * 比用「按机型算出来的精确矩形」多取了一些背景，但 Roi 只支持屏幕比例，先这样。
     */
    public static Roi roi() {
        return Roi.of(0f, 0f, 0.22f, 0.36f);
    }

    @Override public String toString() {
        return "小地图 圆心(" + cx + "," + cy + ")u 匹配半径 " + matchR + "u";
    }
}
