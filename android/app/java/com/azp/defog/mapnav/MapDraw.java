package com.azp.defog.mapnav;

/**
 * 把底图的一块 + 迷雾层画成 ARGB 像素数组（浮窗地图页、全屏同步页共用）。
 * 视口用「中心世界坐标 + 每像素多少世界单位」描述；底图是 MapPack 的 8 位平面（解码后 0~255 亮度）。
 * 纯 Java，可在电脑上自检。
 */
public final class MapDraw {

    public static final int WORLD_SPAN = 16384;

    private MapDraw() { }

    /**
     * @param base        底图（亮度平面），null 时只画深色底
     * @param unitsPerPx  底图 1 个像素等于多少世界单位（= 16384 / 平面边长）
     * @param cx,cy       视口中心的世界坐标
     * @param upp         输出 1 个像素对应多少世界单位
     * @param fog         迷雾层，可为 null；layer 为 SHOWN / SEEN
     */
    public static void render(Plane base, double unitsPerPx, double cx, double cy, double upp,
                              int w, int h, FogMap fog, FogMap.Layer layer, int fogRgb, int fogMaxA, int[] out) {
        int W = base == null ? 0 : base.w, H = base == null ? 0 : base.h;
        for (int y = 0; y < h; y++) {
            double wy = cy + (y - (h - 1) / 2.0) * upp;
            int py = unitsPerPx > 0 ? (int) Math.floor((wy + MapCal.WORLD_HALF) / unitsPerPx) : -1;
            for (int x = 0; x < w; x++) {
                double wx = cx + (x - (w - 1) / 2.0) * upp;
                int px = unitsPerPx > 0 ? (int) Math.floor((wx + MapCal.WORLD_HALF) / unitsPerPx) : -1;
                int v = 16;
                if (base != null && px >= 0 && px < W && py >= 0 && py < H) {
                    v = (int) base.v[py * W + px];
                    if (v < 0) v = 0; else if (v > 255) v = 255;
                }
                out[y * w + x] = 0xFF000000 | (v << 16) | (v << 8) | v;
            }
        }
        if (fog != null && layer != null) {
            int[] fp = new int[w * h];
            FogRender.render(fog, layer, fp, w, h, cx, cy, upp, fogRgb, fogMaxA);
            FogRender.over(out, fp);
        }
    }

    /**
     * 彩色底图版：img 是覆盖整张世界（16384×16384 世界单位）的方形 ARGB 缩略图（边长必须是方形），
     * 采样后叠迷雾，画出来就是「原色地图 + 半透明雾」，擦掉的地方露出原色。
     */
    public static void renderColor(int[] img, int iw, int ih, double cx, double cy, double upp,
                                   int w, int h, FogMap fog, FogMap.Layer layer, int fogRgb, int fogMaxA, int[] out) {
        double uPerPx = iw > 0 ? WORLD_SPAN / (double) iw : 0;
        for (int y = 0; y < h; y++) {
            double wy = cy + (y - (h - 1) / 2.0) * upp;
            double fyRaw = uPerPx > 0 ? (wy + MapCal.WORLD_HALF) / uPerPx - 0.5 : -1;
            int y0 = (int) Math.floor(fyRaw);
            double fy = fyRaw - y0;
            for (int x = 0; x < w; x++) {
                double wx = cx + (x - (w - 1) / 2.0) * upp;
                double fxRaw = uPerPx > 0 ? (wx + MapCal.WORLD_HALF) / uPerPx - 0.5 : -1;
                int x0 = (int) Math.floor(fxRaw);
                double fx = fxRaw - x0;
                int c = 0xFF101820;
                if (img != null && iw > 0 && ih > 0) {
                    int x1 = x0 + 1, y1 = y0 + 1;
                    if (x0 >= 0 && y0 >= 0 && x1 < iw && y1 < ih) {
                        int c00 = img[y0 * iw + x0], c10 = img[y0 * iw + x1], c01 = img[y1 * iw + x0], c11 = img[y1 * iw + x1];
                        double top = 1 - fy, bot = fy, left = 1 - fx, right = fx;
                        int r = (int) (((c00 >> 16 & 255) * left + (c10 >> 16 & 255) * right) * top
                                + ((c01 >> 16 & 255) * left + (c11 >> 16 & 255) * right) * bot);
                        int g = (int) (((c00 >> 8 & 255) * left + (c10 >> 8 & 255) * right) * top
                                + ((c01 >> 8 & 255) * left + (c11 >> 8 & 255) * right) * bot);
                        int b = (int) (((c00 & 255) * left + (c10 & 255) * right) * top
                                + ((c01 & 255) * left + (c11 & 255) * right) * bot);
                        c = 0xFF000000 | (Math.max(0, Math.min(255, r)) << 16) | (Math.max(0, Math.min(255, g)) << 8) | Math.max(0, Math.min(255, b));
                    } else if (x0 >= 0 && y0 >= 0 && x0 < iw && y0 < ih) {
                        c = img[y0 * iw + x0] | 0xFF000000;
                    }
                }
                out[y * w + x] = c;
            }
        }
        if (fog != null && layer != null) {
            int[] fp = new int[w * h];
            FogRender.render(fog, layer, fp, w, h, cx, cy, upp, fogRgb, fogMaxA);
            FogRender.over(out, fp);
        }
    }
}
