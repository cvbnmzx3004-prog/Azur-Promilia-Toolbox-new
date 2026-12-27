package com.azp.defog.mapnav;

/**
 * 把迷雾画成一张半透明的深色图（ARGB 像素数组），盖在大地图 / 浮窗小地图上。纯 Java，Android 端用 Bitmap.setPixels 贴上去。
 * 视口用「世界坐标中心 + 每像素多少世界单位」描述，所以浮窗里的小地图、全屏大地图用同一个函数。
 * 格子边缘用双线性插值做柔边：擦过的格子 → 透明，没擦的 → 满雾。
 */
public final class FogRender {

    private FogRender() { }

    /**
     * @param out    w*h 的 ARGB 数组（只写 alpha 和雾色，不读）
     * @param cx,cy  视口中心的世界坐标
     * @param upp    每像素多少世界单位
     * @param rgb    雾的颜色 0xRRGGBB
     * @param maxA   没擦时的不透明度 0~255
     */
    public static void render(FogMap fog, FogMap.Layer layer, int[] out, int w, int h,
                              double cx, double cy, double upp, int rgb, int maxA) {
        int n = fog.n;
        double cu = fog.cellUnits;
        for (int y = 0; y < h; y++) {
            double wy = cy + (y - (h - 1) / 2.0) * upp;
            double v = (wy + MapCal.WORLD_HALF) / cu - 0.5;
            int j0 = (int) Math.floor(v);
            double fy = v - j0;
            for (int x = 0; x < w; x++) {
                double wx = cx + (x - (w - 1) / 2.0) * upp;
                double u = (wx + MapCal.WORLD_HALF) / cu - 0.5;
                int i0 = (int) Math.floor(u);
                double fx = u - i0;
                double e00 = fog.erasedCell(layer, i0, j0) ? 1 : 0, e10 = fog.erasedCell(layer, i0 + 1, j0) ? 1 : 0;
                double e01 = fog.erasedCell(layer, i0, j0 + 1) ? 1 : 0, e11 = fog.erasedCell(layer, i0 + 1, j0 + 1) ? 1 : 0;
                double e = (e00 * (1 - fx) + e10 * fx) * (1 - fy) + (e01 * (1 - fx) + e11 * fx) * fy;
                int a = (int) Math.round(maxA * (1 - e));
                out[y * w + x] = (a << 24) | (rgb & 0xFFFFFF);
            }
        }
    }

    /** 把 fog（ARGB，带 alpha）盖到 base（不透明 ARGB）上，结果写回 base。给预览图 / 测试用 */
    public static void over(int[] base, int[] fog) {
        for (int i = 0; i < base.length; i++) {
            int f = fog[i], a = f >>> 24;
            if (a == 0) continue;
            int b = base[i];
            int r = ((f >> 16 & 255) * a + (b >> 16 & 255) * (255 - a)) / 255;
            int g = ((f >> 8 & 255) * a + (b >> 8 & 255) * (255 - a)) / 255;
            int bl = ((f & 255) * a + (b & 255) * (255 - a)) / 255;
            base[i] = 0xFF000000 | r << 16 | g << 8 | bl;
        }
    }
}
