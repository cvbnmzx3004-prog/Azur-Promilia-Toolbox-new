package com.azp.defog.mapnav;

/**
 * 全屏地图的取景：中心的世界坐标（cx, cy）+ 每个屏幕像素等于多少世界单位（upp）。
 * 拖动、以手指为中心的缩放、限制范围、「看全图」都在这里算，界面代码只管把手势翻译成这几个调用。纯 Java。
 */
public final class ViewXform {

    public double cx, cy, upp = 8;
    public int w = 1, h = 1;
    /** 最小 / 最大放大倍数对应的 upp 范围（setSize 时按屏幕重算） */
    public double minUpp = 1, maxUpp = 64;

    /** 最大放大时一个屏幕像素 = 多少世界单位（越小放得越大）。2 世界单位 ≈ 0.25 米（新芽山谷），100 米圈在屏幕上约 400 像素半径；底图本身只有 8 世界单位/像素，再放大只是变糊 */
    public static final double MAX_ZOOM_UPP = 2.0;

    public void setSize(int w, int h) {
        this.w = Math.max(1, w); this.h = Math.max(1, h);
        // 最小：整张图（16384）刚好塞进屏幕短边再留一点边
        minUpp = MapCal.WORLD_SPAN * 1.04 / Math.min(this.w, this.h);
        maxUpp = MAX_ZOOM_UPP;
        if (minUpp < maxUpp) minUpp = maxUpp;
        upp = clampUpp(upp);
        clampCenter();
    }

    public double clampUpp(double u) { return Math.max(maxUpp, Math.min(minUpp, u)); }

    public double sx(double wx) { return w / 2.0 + (wx - cx) / upp; }

    public double sy(double wy) { return h / 2.0 + (wy - cy) / upp; }

    public double wx(double sx) { return cx + (sx - w / 2.0) * upp; }

    public double wy(double sy) { return cy + (sy - h / 2.0) * upp; }

    /** 手指拖了 dx, dy 像素：地图跟着手走 */
    public void panBy(double dxPx, double dyPx) {
        cx -= dxPx * upp;
        cy -= dyPx * upp;
        clampCenter();
    }

    /** 以屏幕点 (fx, fy) 为不动点缩放：factor > 1 放大 */
    public void zoomAt(double fx, double fy, double factor) {
        double wx0 = wx(fx), wy0 = wy(fy);
        upp = clampUpp(upp / factor);
        cx = wx0 - (fx - w / 2.0) * upp;
        cy = wy0 - (fy - h / 2.0) * upp;
        clampCenter();
    }

    public void centerOn(double wx, double wy) {
        cx = wx; cy = wy;
        clampCenter();
    }

    /** 中心不能离开世界范围太远：最多到边界 */
    public void clampCenter() {
        double half = MapCal.WORLD_HALF;
        cx = Math.max(-half, Math.min(half, cx));
        cy = Math.max(-half, Math.min(half, cy));
    }

    /** 看全图 */
    public void fitAll() {
        upp = minUpp;
        cx = 0; cy = 0;
    }

    /** 看以 (wx, wy) 为中心、边长 spanUnits 世界单位的一块（放得比 maxUpp 更大就按 maxUpp） */
    public void fitSpan(double wx, double wy, double spanUnits) {
        upp = clampUpp(spanUnits / Math.min(w, h));
        cx = wx; cy = wy;
        clampCenter();
    }

    /** 屏幕点 (px, py) 是不是在一个屏幕半径 r 内靠近世界点 (wx, wy) */
    public boolean near(double wx, double wy, double px, double py, double rPx) {
        double dx = sx(wx) - px, dy = sy(wy) - py;
        return dx * dx + dy * dy <= rPx * rPx;
    }
}
