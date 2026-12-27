import com.azp.defog.mapnav.ArrowHeading;
import com.azp.defog.mapnav.FogMap;
import com.azp.defog.mapnav.MapCal;
import com.azp.defog.mapnav.MapDraw;
import com.azp.defog.mapnav.MapPack;
import com.azp.defog.mapnav.MiniMapGeometry;
import com.azp.defog.mapnav.Plane;
import com.azp.defog.vision.Frame;
import java.util.Map;

/**
 * 地图包解析 / 动态换算 / 8 位平面 / 绘制 的自检（纯 Java）。
 * 样例取自 promilia-map-tool-desktop-v1.0.12 的 manifest.json 与 data/official/*-worldmap.json 的 transform 块。
 */
public class MapPackTests {

    static void check(boolean ok, String what) { SelfTest.check(ok, what); }
    static void section(String s) { SelfTest.section(s); }

    static final String MANIFEST = "{\n"
            + "  \"packageVersion\": \"2160028\",\n"
            + "  \"maps\": [\n"
            + "    { \"map\": \"shalulu\", \"nativeSize\": [2048, 2048], \"sourceTextures\": 1 },\n"
            + "    { \"map\": \"xinaya\", \"nativeSize\": [8192, 8192], \"sourceTextures\": 64, \"tiles\": 1360, \"zoomLevels\": [4, 5, 6, 7] },\n"
            + "    { \"map\": \"fulisi\", \"nativeSize\": [8192, 8192], \"sourceTextures\": 64, \"tiles\": 1360, \"zoomLevels\": [4, 5, 6, 7] }\n"
            + "  ]\n"
            + "}";

    static final String XINAYA = "{\n  \"transform\": {\n"
            + "    \"mode\": \"world_area_scene_to_centered_native\",\n"
            + "    \"mapSize\": \"8192|8192\", \"mapOffset\": \"11|-44\", \"mapRotation\": 0,\n"
            + "    \"sceneSize\": \"2100|2100\", \"mapWidth\": 16384, \"mapHeight\": 16384,\n"
            + "    \"note\": \"literal } and { in a string\"\n  },\n  \"next\": 1\n}";

    static final String SHALULU = "{\"transform\": {\"mapSize\": \"2048|2048\", \"mapOffset\": \"20|-2.2894\", \"mapRotation\": 180, \"sceneSize\": \"350|350\", \"mapWidth\": 2048}}";

    public static void run() {
        section("地图包：manifest / transform / 动态换算");
        MapPack.Manifest m = MapPack.parseManifest(MANIFEST);
        check("2160028".equals(m.version), "packageVersion 解析 = 2160028");
        check(m.maps.size() == 3, "三张地图（shalulu / xinaya / fulisi）");
        MapPack.MapEntry xinaya = null, shalulu = null;
        for (MapPack.MapEntry e : m.maps) { if (e.id.equals("xinaya")) xinaya = e; if (e.id.equals("shalulu")) shalulu = e; }
        check(xinaya != null && xinaya.tiled && xinaya.zooms.length == 4 && xinaya.nativeW == 8192, "xinaya 是分块图，zoom 4~7，native 8192");
        check(shalulu != null && !shalulu.tiled && shalulu.nativeW == 2048, "shalulu 是单图，2048");
        check(MapPack.pickZoom(xinaya, 4096) == 6, "默认拼 z6（4096²）");
        check(MapPack.pickZoom(xinaya, 2048) == 5, "上限 2048 时拼 z5");
        check(MapPack.pickZoom(shalulu, 4096) == -1, "单图没有 zoom");
        check(MapPack.zoomSide(6) == 4096 && MapPack.zoomSide(7) == 8192, "zoom 边长 4096 / 8192");

        MapPack.Transform tx = MapPack.parseTransform(XINAYA);
        check(Math.abs(tx.sceneSize - 2100) < 1e-9 && Math.abs(tx.offX - 11) < 1e-9 && Math.abs(tx.offZ + 44) < 1e-9, "xinaya transform 字段");
        check(tx.mapSize == 8192 && !tx.flipped, "xinaya mapSize 8192、不翻转");
        MapPack.Transform ts = MapPack.parseTransform(SHALULU);
        check(Math.abs(ts.sceneSize - 350) < 1e-9 && ts.flipped && ts.mapSize == 2048 && Math.abs(ts.offZ + 2.2894) < 1e-9, "shalulu transform（180° 翻转）");

        MapPack.Meta mx = MapPack.metaFrom("xinaya", "2160028", tx, 4096);
        check(Math.abs(mx.mmScale - 1.3675) < 1e-3, "z6 xinaya mmScale ≈ 1.3675（" + mx.mmScale + "）");
        check(Math.abs(mx.unitsPerPx() - 4.0) < 1e-9, "4096² 平面每像素 4 世界单位");
        MapCal cx = mx.cal();
        check(cx.texturePx == 8192 && !cx.flipped && Math.abs(cx.unitsPerMeter - 16384.0 / 2100) < 1e-9, "动态 MapCal 与常量表一致");
        MapPack.Meta ms = MapPack.metaFrom("shalulu", "2160028", ts, 2048);
        check(Math.abs(ms.mmScale - 2.735) < 1e-3, "shalulu 2048² mmScale ≈ 2.735（" + ms.mmScale + "）");
        check(ms.cal().flipped && Math.abs(ms.cal().unitsPerMeter - 16384.0 / 350) < 1e-9, "shalulu MapCal 翻转 + 46.81 单位/米");

        MapPack.Meta back = MapPack.parseMeta(MapPack.metaText(mx));
        check(back.id.equals("xinaya") && back.side == 4096 && back.pkg.equals("2160028") && Math.abs(back.mmScale - mx.mmScale) < 1e-9
                && back.texturePx == 8192 && !back.flipped && Math.abs(back.offZ + 44) < 1e-9, "meta 文本往返一致");

        MapPack.Meta pending = MapPack.metaFrom("new-area", "3217420", null, 2048);
        pending.referenceOnly = true;
        MapPack.Meta pendingBack = MapPack.parseMeta(MapPack.metaText(pending));
        check(!pendingBack.calibrated && pendingBack.referenceOnly && pendingBack.mmScale == 0,
                "缺少投影参数的新地图可保存资源元数据，但不会生成错误换算");
        Map<String, Object> registryMap = new java.util.LinkedHashMap<String, Object>();
        registryMap.put("projection", MapPack.parse("{\"sceneSize\":[2500,2500],\"mapOffset\":[600,600],\"rotation\":0}"));
        MapPack.Transform projected = MapPack.parseProjection(registryMap);
        check(projected != null && projected.sceneSize == 2500 && projected.offX == 600 && projected.offZ == 600,
                "从新版 registry projection 读取场景大小与偏移");
        Map<String, Object> rotated = new java.util.LinkedHashMap<String, Object>();
        rotated.put("projection", MapPack.parse("{\"sceneSize\":[2200,2200],\"mapOffset\":[-300,400],\"rotation\":90}"));
        check(MapPack.parseProjection(rotated) == null, "不支持的 90° 投影不冒险套用错误坐标");

        section("地图包：8 位平面 + 视口绘制 + 迷雾叠加");
        Plane p = new Plane(8, 8);
        for (int i = 0; i < 64; i++) p.v[i] = (i % 2 == 0) ? 200 : 50;
        Plane q = MapPack.from8(MapPack.to8(p), 8, 8);
        boolean same = true;
        for (int i = 0; i < 64; i++) if (Math.abs(q.v[i] - p.v[i]) > 1e-3) same = false;
        check(same, "8 位平面编码 / 解码逐像素一致");

        Plane flat = new Plane(8, 8);
        for (int i = 0; i < 64; i++) flat.v[i] = 120;
        int[] out = new int[5 * 5];
        MapDraw.render(flat, 16384.0 / 8, 0, 0, 16384.0 / 8, 5, 5, null, null, 0x000000, 160, out);
        int c = out[12];
        check(((c >> 16) & 255) == 120 && ((c >> 8) & 255) == 120, "绘制按世界坐标取到底图亮度（120）");
        check((out[0] >> 16 & 255) == 120, "同一张平图边缘也一样（在底图范围内）");
        MapDraw.render(flat, 16384.0 / 8, 0, 0, 16384.0 / 8, 5, 5, null, null, 0x000000, 160, out);
        check((out[0] >> 24 & 255) == 255, "输出不透明");
        int[] oob = new int[3 * 3];
        MapDraw.render(flat, 16384.0 / 8, 9000, 9000, 16384.0 / 8, 3, 3, null, null, 0x000000, 160, oob);
        check(((oob[4] >> 16) & 255) == 16, "视口在底图外画深色底（16）");

        MapCal cal = MapCal.XINAYA;
        FogMap fm = new FogMap(cal, 4.0);
        fm.eraseDisc(FogMap.Layer.SHOWN, 0, 0, cal.metersToUnits(100));
        int[] withFog = new int[9 * 9];
        MapDraw.render(flat, 16384.0 / 8, 0, 0, 16384.0 / 8, 9, 9, fm, FogMap.Layer.SHOWN, 0x0A1325, 200, withFog);
        int center = (withFog[4 * 9 + 4] >> 16) & 255;
        int far = (withFog[0] >> 16) & 255;
        check(center == 120, "走过的中心不盖雾（120）");
        check(far < 120, "没走过的地方被雾盖暗（" + far + " < 120）");
        int[] none = new int[9 * 9];
        MapDraw.render(flat, 16384.0 / 8, 0, 0, 16384.0 / 8, 9, 9, null, null, 0x0A1325, 200, none);
        check(far < ((none[0] >> 16) & 255), "雾确实改变了像素");

        // highPass 改成滑动窗口后要和原来「减方框平均」的定义一致（拿一个小平面直接算参考值）
        Plane src = new Plane(40, 30);
        for (int i = 0; i < src.v.length; i++) src.v[i] = (float) ((i * 37) % 251);
        Plane hp = src.highPass(3);
        double maxErr = 0;
        for (int y = 0; y < 30; y++) for (int x = 0; x < 40; x++) {
            double sum = 0; int n = 0;
            for (int j = Math.max(0, y - 3); j <= Math.min(29, y + 3); j++)
                for (int k = Math.max(0, x - 3); k <= Math.min(39, x + 3); k++) { sum += src.v[j * 40 + k]; n++; }
            maxErr = Math.max(maxErr, Math.abs(hp.v[y * 40 + x] - (src.v[y * 40 + x] - sum / n)));
        }
        check(maxErr < 0.01, "highPass 滑动窗口结果与方框平均定义一致（最大误差 " + String.format("%.4f", maxErr) + "）");

        // 彩色底图 + 雾：走过的位置露出原色，没走过的被雾盖暗
        int[] cimg = new int[64 * 64];
        java.util.Arrays.fill(cimg, 0xFF336699);
        int[] cout = new int[9 * 9];
        MapDraw.renderColor(cimg, 64, 64, 0, 0, 256.0, 9, 9, null, null, 0x0A1325, 190, cout);
        check((cout[40] & 0xFFFFFF) == 0x336699, "彩色底图无雾时是原色（0x336699）");
        FogMap fc = new FogMap(MapCal.XINAYA, 4.0);
        fc.eraseDisc(FogMap.Layer.SHOWN, 0, 0, MapCal.XINAYA.metersToUnits(100));
        MapDraw.renderColor(cimg, 64, 64, 0, 0, 256.0, 9, 9, fc, FogMap.Layer.SHOWN, 0x0A1325, 190, cout);
        check((cout[40] & 0xFFFFFF) == 0x336699, "彩色底图：擦掉雾的中心露出原色");
        check((cout[0] & 0xFFFFFF) != 0x336699, "彩色底图：没走过的地方被雾盖住");
    }

    /** 金色箭头朝上/右/下/左（180° 等）合成帧，ArrowHeading 应该给出同一方向 */
    static void arrowHeading() {
        section("金色箭头朝向估计（航位推算用）");
        double[] degs = { 270, 0, 90, 180, 225 };
        for (double deg : degs) {
            Frame f = arrowFrame(deg);
            ArrowHeading.Est e = ArrowHeading.estimate(f, MiniMapGeometry.DEFAULT);
            if (e == null) { check(false, "合成箭头 " + deg + "° 没能估出方向"); continue; }
            double want = Math.toRadians(deg);
            double diff = Math.abs(Math.atan2(Math.sin(e.angleRad - want), Math.cos(e.angleRad - want)));
            check(Math.toDegrees(diff) < 20, "箭头指向 " + deg + "°：估计 " + String.format("%.0f", Math.toDegrees(e.angleRad)) + "°（差 " + String.format("%.0f", Math.toDegrees(diff)) + "°）");
        }
        Frame none = new Frame(new int[400 * 300], 400, 300, 400, 720, 0, 0);
        check(ArrowHeading.estimate(none, MiniMapGeometry.DEFAULT) == null, "没有金色箭头时返回 null，不乱猜");
    }

    static Frame arrowFrame(double deg) {
        int w = 400, h = 300;
        int[] px = new int[w * h];
        java.util.Arrays.fill(px, 0xFF203A28);
        double cx = 197, cy = 113;
        double a = Math.toRadians(deg);
        double dx = Math.cos(a), dy = Math.sin(a);
        double[][ ] p = { { cx + dx * 8, cy + dy * 8 }, { cx - dx * 4 - dy * 5, cy - dy * 4 + dx * 5 }, { cx - dx * 4 + dy * 5, cy - dy * 4 - dx * 5 } };
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            double d1 = (x - p[1][0]) * (p[0][1] - p[1][1]) - (p[0][0] - p[1][0]) * (y - p[1][1]);
            double d2 = (x - p[2][0]) * (p[1][1] - p[2][1]) - (p[1][0] - p[2][0]) * (y - p[2][1]);
            double d3 = (x - p[0][0]) * (p[2][1] - p[0][1]) - (p[2][0] - p[0][0]) * (y - p[0][1]);
            boolean neg = d1 < 0 || d2 < 0 || d3 < 0, pos = d1 > 0 || d2 > 0 || d3 > 0;
            if (!(neg && pos)) px[y * w + x] = 0xFFFBE486;
        }
        return new Frame(px, w, h, w, 720, 0, 0);
    }
}
