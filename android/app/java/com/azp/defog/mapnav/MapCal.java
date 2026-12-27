package com.azp.defog.mapnav;

/**
 * 一张大地图的「世界单位 ↔ 游戏坐标（米）」换算。
 *
 * 世界单位沿用星图工具的 16384×16384 方形（边界 ±8192）：x = lng，y = -lat（向南为正，和底图像素同向）。
 * 游戏坐标是游戏场景里的 (x, z)，单位按引擎的「米」。换算是严格线性的：
 *     lng = 世界单位每米 × (游戏x − offX)        lat = 世界单位每米 × (游戏z − offZ)
 * 这个关系来自星图项目 data/official/*-worldmap.json 里每个点同时带的 game 坐标和 map 坐标：
 * 新芽山谷 7153 个点、弗利斯 5875 个点做最小二乘，两个方向的最大残差都是 0.001 世界单位；
 * 世界单位每米 = 16384 / sceneSize（新芽山谷 sceneSize 2100，弗利斯 2500），offX/offZ 就是 world_area 的 mapOffset。
 *
 * 夏露露村（shalulu）的换算多了一个 180° 旋转（星图配置 mapRotation = 180）：世界 x、y 的方向都和游戏 x、z 相反（x 反号，
 * y 不再取负）。252 个点做最小二乘，最大残差 0.004 世界单位；sceneSize 350，mapOffset (20, -2.2894)，底图 2048×2048，
 * 1 个底图像素 = 8 世界单位。
 *
 * 「游戏单位就是米」是个假设：证据是骑行实录里量到的最高速度换算成 8.79 单位/秒，和游戏里坐骑旁边显示的 878 吻合（÷100）；
 * 还没有拿游戏里「特殊标记上的距离数字」逐点核对过，所以 100 米半径是否严格等于 100 个游戏单位仍待核对。
 */
public final class MapCal {

    public static final double WORLD_SPAN = 16384.0;
    public static final double WORLD_HALF = 8192.0;

    /**
     * 小地图贴图的缩放：游戏的小地图把大地图贴图按固定的界面比例画出来，1 个界面单位 u（屏幕高度 / 720）
     * 对应约 2.735 张贴图像素。贴图在野外大地图是 8192²、在村庄是 2048²，所以同样 1u 在三张图上对应的世界距离不同
     * （新芽山谷 5.48、弗利斯 5.48、夏露露村 2.73 世界单位），但「贴图像素 / u」是同一个数。
     * 实测：夏露露村 2.725 / 2.725 / 2.725（3 帧），野外 2.740；这里取 2.735 当初值，Locator.calibrateScale 再精修。
     */
    public static final double MINIMAP_TEXEL_PER_U = 2.735;

    public static final MapCal XINAYA = new MapCal("xinaya", 2100, 11, -44);
    public static final MapCal FULISI = new MapCal("fulisi", 2500, 600, 600);
    /** 夏露露村：2048² 贴图，旋转 180° */
    public static final MapCal SHALULU = new MapCal("shalulu", 350, 20, -2.2894, true, 2048);

    public final String id;
    public final double sceneSize;
    /** 1 个游戏单位（米）等于多少世界单位 */
    public final double unitsPerMeter;
    public final double offX, offZ;
    /** 地图在星图里旋转了 180°：世界 x、y 的方向都和游戏 x、z 相反 */
    public final boolean flipped;
    /** 游戏里这张大地图贴图的边长（像素）；小地图的缩放要用它换算 */
    public final int texturePx;

    public MapCal(String id, double sceneSize, double offX, double offZ) {
        this(id, sceneSize, offX, offZ, false, 8192);
    }

    public MapCal(String id, double sceneSize, double offX, double offZ, boolean flipped, int texturePx) {
        this.id = id; this.sceneSize = sceneSize; this.offX = offX; this.offZ = offZ;
        this.flipped = flipped; this.texturePx = texturePx;
        this.unitsPerMeter = WORLD_SPAN / sceneSize;
    }

    public static MapCal forId(String id) {
        if (XINAYA.id.equals(id)) return XINAYA;
        if (FULISI.id.equals(id)) return FULISI;
        if (SHALULU.id.equals(id)) return SHALULU;
        return null;
    }

    /**
     * 小地图缩放的初值：底图每个界面单位 u 对应多少「底图像素」。
     * @param basePlanePx 拼好的底图的边长（像素）；野外 z6 是 4096、z5 是 2048，夏露露村是 2048
     */
    public double basePxPerU(double basePlanePx) {
        return MINIMAP_TEXEL_PER_U * basePlanePx / texturePx;
    }

    public double metersToUnits(double m) { return m * unitsPerMeter; }

    public double unitsToMeters(double u) { return u / unitsPerMeter; }

    /** 世界坐标（x，y 向南为正）→ 游戏坐标 {x, z} */
    public double[] toGame(double wx, double wy) {
        double sx = flipped ? -1 : 1, sy = flipped ? 1 : -1;
        return new double[]{wx / (sx * unitsPerMeter) + offX, wy / (sy * unitsPerMeter) + offZ};
    }

    /** 游戏坐标 (x, z) → 世界坐标 {x, y}（y 向南为正） */
    public double[] fromGame(double gx, double gz) {
        double sx = flipped ? -1 : 1, sy = flipped ? 1 : -1;
        return new double[]{sx * (gx - offX) * unitsPerMeter, sy * (gz - offZ) * unitsPerMeter};
    }
}
