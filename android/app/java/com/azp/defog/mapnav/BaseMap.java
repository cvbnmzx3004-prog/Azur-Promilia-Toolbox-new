package com.azp.defog.mapnav;

/**
 * 一张底图：亮度平面 + 它和世界坐标、和小地图的换算。底图本身不进工具包（游戏素材，不在任何开源授权内），
 * 由用户在本机导入或从本机游戏客户端取得（见执行书的 MapSource 一节），这个类只负责「拿到平面之后怎么用」。
 */
public final class BaseMap {

    public final String id;
    public final Plane plane;
    /** 底图上 1u（屏幕 720 高时的 1 个小地图像素）对应多少个底图像素。由「小地图截图 ↔ 底图」的一次多尺度匹配标定（见 Locator.calibrateScale） */
    public final double mmScale;
    /** 平面像素 (0,0) 的世界坐标，以及一个平面像素等于多少世界单位。世界坐标沿用星图工具的 16384×16384 体系（边界 ±8192） */
    public final double worldX0, worldY0, unitsPerPx;

    private Plane match;
    private final java.util.HashMap<Integer, Plane> coarseMap = new java.util.HashMap<>();

    public BaseMap(String id, Plane plane, double mmScale, double worldX0, double worldY0, double unitsPerPx) {
        this.id = id; this.plane = plane; this.mmScale = mmScale;
        this.worldX0 = worldX0; this.worldY0 = worldY0; this.unitsPerPx = unitsPerPx;
    }

    public double worldX(double px) { return worldX0 + px * unitsPerPx; }

    public double worldY(double py) { return worldY0 + py * unitsPerPx; }

    /** 匹配用的图：底图高通后的结果（半径按小地图比例换算，和 Template.Source 里对画面做的高通对应），算一次缓存起来 */
    public synchronized Plane match() {
        if (match == null) match = plane.highPass((int) Math.round(MiniMapGeometry.HP_U * mmScale));
        return match;
    }

    /** 整数倍缩小的匹配图（全图搜索的粗尺度用），算一次缓存起来 */
    public synchronized Plane coarse(int f) {
        if (f <= 1) return match();
        Plane c = coarseMap.get(f);
        if (c == null) { c = match().shrink(f); coarseMap.put(f, c); }
        return c;
    }
}
