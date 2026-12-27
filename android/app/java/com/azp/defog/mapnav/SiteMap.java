package com.azp.defog.mapnav;

/**
 * 联网星图（promilia.wiki 互动地图）的地图编号和坐标换算。
 *
 * 线上网站和桌面版星图工具不是同一套坐标（1.3.0024 按桌面版的 ±8192 发位置，视图被移到地图外面，所以底图空白、跟随无效）：
 *   · 地图编号是 tc-100000（新芽山谷）、tc-101000（弗利斯）、tc-200000（夏露露村），网址参数 ?map=编号 直接打开；
 *   · 坐标是 lng 0~N 向东、lat 0~N 向北，N = 8192（野外）/ 2048（夏露露村）。
 * 世界单位（±8192，y 向南）→ 网站：lng = (wx + 8192) × N / 16384，lat = N − (wy + 8192) × N / 16384。
 * 用公开素材包里该网站的 27139 个点位逐点核对过，误差 ≤ 0.0001。
 * 纯 Java，不依赖 android.*。
 */
public final class SiteMap {

    public static final SiteMap XINAYA = new SiteMap("xinaya", "tc-100000", 8192);
    public static final SiteMap FULISI = new SiteMap("fulisi", "tc-101000", 8192);
    public static final SiteMap SHALULU = new SiteMap("shalulu", "tc-200000", 2048);

    /** 本工具里的地图 id、网站的地图编号、网站坐标的边长 */
    public final String mapId, siteId;
    public final double side;

    private SiteMap(String mapId, String siteId, double side) {
        this.mapId = mapId; this.siteId = siteId; this.side = side;
    }

    /** 没有对应的线上地图返回 null */
    public static SiteMap of(String mapId) {
        if (XINAYA.mapId.equals(mapId)) return XINAYA;
        if (FULISI.mapId.equals(mapId)) return FULISI;
        if (SHALULU.mapId.equals(mapId)) return SHALULU;
        return null;
    }

    public double lng(double wx) { return (wx + MapCal.WORLD_HALF) * side / MapCal.WORLD_SPAN; }

    public double lat(double wy) { return side - (wy + MapCal.WORLD_HALF) * side / MapCal.WORLD_SPAN; }

    public double worldX(double lng) { return lng * MapCal.WORLD_SPAN / side - MapCal.WORLD_HALF; }

    public double worldY(double lat) { return (side - lat) * MapCal.WORLD_SPAN / side - MapCal.WORLD_HALF; }

    /** 世界单位的长度 → 网站单位的长度 */
    public double len(double units) { return units * side / MapCal.WORLD_SPAN; }
}
