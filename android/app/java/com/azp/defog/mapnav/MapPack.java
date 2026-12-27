package com.azp.defog.mapnav;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 桌面地图工具（promilia-map-tool-desktop）的「地图包」解析与本机索引格式。
 *
 * 兼容旧版源码包（manifest / PNG 瓦片）和新版构建包（WebP 单图 / Base64-Gzip JS 点位）。
 * 底图由 Android 侧解码成 8 位亮度平面存本机，这里不碰图片。
 * 纯 Java，不依赖 Android，可以在电脑上自检。
 */
public final class MapPack {

    private MapPack() { }

    public static final int WORLD_SPAN = 16384;
    /**
     * 手机端默认拼到 4096×4096（z6，每图 256 张瓦片）。
     * 真机实测：z5（2048²）底图对 1612×720 的小地图匹配不上（去图标后只有 0.45~0.54，门槛 0.78），
     * z6 能稳定 TRACKING（0.80）——所以必须用 z6。highPass 已改成滑动窗口，不再分配整张 double 积分图。
     */
    public static final int MAX_SIDE = 4096;

    public static final class MapEntry {
        public String id = "";
        public int nativeW, nativeH;
        public boolean tiled;           // manifest 里有 zoomLevels = 分块瓦片
        public int[] zooms = new int[0];
    }

    public static final class Manifest {
        public String version = "";
        public final List<MapEntry> maps = new ArrayList<>();
    }

    /** worldmap JSON 的 transform 块（只取定位要用的字段） */
    public static final class Transform {
        public double sceneSize = 0, offX = 0, offZ = 0;
        public int mapSize = 0;         // 游戏贴图边长（texturePx）
        public boolean flipped = false; // mapRotation == 180
    }

    /** 本机导入后的一张地图：平面边长、坐标换算、来源包版本 */
    public static final class Meta {
        public String id = "";
        public String pkg = "";
        public int side = 0;            // 8 位平面边长（像素）
        public int texturePx = 0;       // 游戏贴图边长
        public double sceneSize = 0, offX = 0, offZ = 0;
        public boolean flipped = false;
        public double mmScale = 0;      // 1u 对应多少底图像素
        /** 缺少可靠投影参数时仍可保存底图和点位，但不能用于玩家定位。 */
        public boolean calibrated = true;
        /** 上游标记为 referenceOnly 的示意图，不作为可定位地图。 */
        public boolean referenceOnly = false;

        public double unitsPerPx() { return side > 0 ? WORLD_SPAN / (double) side : 0; }

        public MapCal cal() {
            return new MapCal(id, sceneSize, offX, offZ, flipped, texturePx > 0 ? texturePx : side);
        }
    }

    // ------------------------------------------------------------ 小 JSON 读取器

    private static final class P {
        final String s;
        int i;
        P(String s) { this.s = s; }

        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

        Object value() {
            ws();
            if (i >= s.length()) throw new IllegalArgumentException("JSON 提前结束");
            char c = s.charAt(i);
            if (c == '{') return obj();
            if (c == '[') return arr();
            if (c == '"') return str();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int j = i;
            while (j < s.length() && "-+0123456789.eE".indexOf(s.charAt(j)) >= 0) j++;
            if (j == i) throw new IllegalArgumentException("JSON 不认识的字符: " + c);
            String num = s.substring(i, j);
            i = j;
            return Double.valueOf(Double.parseDouble(num));
        }

        Map<String, Object> obj() {
            Map<String, Object> m = new LinkedHashMap<>();
            ws(); i++; // {
            while (true) {
                ws();
                if (i >= s.length()) throw new IllegalArgumentException("JSON 对象未闭合");
                if (s.charAt(i) == '}') { i++; return m; }
                if (s.charAt(i) == ',') { i++; continue; }
                String k = str();
                ws();
                if (i >= s.length() || s.charAt(i) != ':') throw new IllegalArgumentException("JSON 缺少冒号");
                i++;
                m.put(k, value());
            }
        }

        List<Object> arr() {
            List<Object> l = new ArrayList<>();
            ws(); i++; // [
            while (true) {
                ws();
                if (i >= s.length()) throw new IllegalArgumentException("JSON 数组未闭合");
                if (s.charAt(i) == ']') { i++; return l; }
                if (s.charAt(i) == ',') { i++; continue; }
                l.add(value());
            }
        }

        String str() {
            ws();
            if (i >= s.length() || s.charAt(i) != '"') throw new IllegalArgumentException("JSON 缺少字符串");
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c != '\\') { sb.append(c); continue; }
                if (i >= s.length()) break;
                char e = s.charAt(i++);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        if (i + 4 <= s.length()) {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        break;
                    default: sb.append(e);
                }
            }
            throw new IllegalArgumentException("JSON 字符串未闭合");
        }
    }

    public static Object parse(String json) { return new P(json).value(); }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> obj(Object o) {
        if (!(o instanceof Map)) throw new IllegalArgumentException("不是 JSON 对象");
        return (Map<String, Object>) o;
    }

    private static String str(Map<String, Object> m, String k, String def) {
        Object v = m.get(k);
        return v instanceof String ? (String) v : def;
    }

    private static double num(Map<String, Object> m, String k, double def) {
        Object v = m.get(k);
        return v instanceof Number ? ((Number) v).doubleValue() : def;
    }

    /** "11|-44" → 第一个数 */
    private static double first(String v) {
        try {
            int i = v.indexOf('|');
            return Double.parseDouble((i >= 0 ? v.substring(0, i) : v).trim());
        } catch (Exception e) { return 0; }
    }

    private static int firstInt(String v) {
        return (int) Math.round(first(v));
    }

    // ------------------------------------------------------------ manifest / transform

    public static Manifest parseManifest(String json) {
        Map<String, Object> root = obj(parse(json));
        Manifest m = new Manifest();
        m.version = str(root, "packageVersion", "");
        Object maps = root.get("maps");
        if (maps instanceof List) {
            for (Object o : (List<?>) maps) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> mm = obj(o);
                MapEntry e = new MapEntry();
                e.id = str(mm, "map", "");
                if (e.id.isEmpty()) continue;
                Object ns = mm.get("nativeSize");
                if (ns instanceof List && ((List<?>) ns).size() >= 2) {
                    e.nativeW = ((Number) ((List<?>) ns).get(0)).intValue();
                    e.nativeH = ((Number) ((List<?>) ns).get(1)).intValue();
                }
                Object zs = mm.get("zoomLevels");
                if (zs instanceof List && !((List<?>) zs).isEmpty()) {
                    List<Integer> zl = new ArrayList<>();
                    for (Object z : (List<?>) zs) if (z instanceof Number) zl.add(((Number) z).intValue());
                    e.zooms = new int[zl.size()];
                    for (int i = 0; i < zl.size(); i++) e.zooms[i] = zl.get(i);
                    e.tiled = e.zooms.length > 0;
                }
                m.maps.add(e);
            }
        }
        return m;
    }

    /** 从 worldmap 文本里抠出 "transform": { ... } 并解析（文件只读前几 KB 就够） */
    public static Transform parseTransform(String text) {
        int k = text.indexOf("\"transform\"");
        if (k < 0) throw new IllegalArgumentException("没有 transform");
        int b = text.indexOf('{', k);
        if (b < 0) throw new IllegalArgumentException("transform 缺少 {");
        int depth = 0;
        boolean inStr = false;
        int end = -1;
        for (int i = b; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) { end = i + 1; break; }
            }
        }
        if (end < 0) throw new IllegalArgumentException("transform 未闭合");
        Map<String, Object> t = obj(parse(text.substring(b, end)));
        Transform x = new Transform();
        x.sceneSize = first(str(t, "sceneSize", ""));
        String off = str(t, "mapOffset", "");
        int bar = off.indexOf('|');
        x.offX = first(off);
        x.offZ = bar >= 0 ? first(off.substring(bar + 1)) : 0;
        x.mapSize = firstInt(str(t, "mapSize", ""));
        x.flipped = Math.abs(num(t, "mapRotation", 0)) % 360 == 180;
        return x;
    }

    /**
     * 从新版 map-registry.json 的 projection 读取坐标换算。
     * 当前 MapCal 只支持 0° / 180°；其它旋转角度不猜测，底图和点位仍可导入，但标记为未校准。
     */
    @SuppressWarnings("unchecked")
    public static Transform parseProjection(Object mapObject) {
        if (!(mapObject instanceof Map)) return null;
        Object po = ((Map<String, Object>) mapObject).get("projection");
        if (!(po instanceof Map)) return null;
        Map<String, Object> p = (Map<String, Object>) po;
        Object ss = p.get("sceneSize"), mo = p.get("mapOffset");
        if (!(ss instanceof List) || !(mo instanceof List) ||
                ((List<?>) ss).size() < 2 || ((List<?>) mo).size() < 2) return null;
        try {
            double sx = ((Number) ((List<?>) ss).get(0)).doubleValue();
            double sz = ((Number) ((List<?>) ss).get(1)).doubleValue();
            double ox = ((Number) ((List<?>) mo).get(0)).doubleValue();
            double oz = ((Number) ((List<?>) mo).get(1)).doubleValue();
            double rotation = p.get("rotation") instanceof Number
                    ? ((Number) p.get("rotation")).doubleValue() : 0;
            if (!(sx > 0) || !(sz > 0) || Math.abs(sx - sz) > 0.001) return null;
            boolean flipped = Math.abs(Math.abs(rotation) - 180.0) < 0.01;
            if (!(Math.abs(rotation) < 0.01 || flipped)) return null;
            Transform t = new Transform();
            t.sceneSize = sx; t.offX = ox; t.offZ = oz;
            t.flipped = flipped;
            return t;
        } catch (Throwable ignored) { return null; }
    }

    public static Meta metaFrom(String id, String pkg, Transform t, int side) {
        Meta m = new Meta();
        m.id = id;
        m.pkg = pkg;
        m.side = side;
        m.calibrated = t != null && t.sceneSize > 0;
        if (m.calibrated) {
            m.texturePx = t.mapSize > 0 ? t.mapSize : side;
            m.sceneSize = t.sceneSize;
            m.offX = t.offX;
            m.offZ = t.offZ;
            m.flipped = t.flipped;
            m.mmScale = m.cal().basePxPerU(side);
        } else {
            m.texturePx = side;
            m.sceneSize = 0;
            m.mmScale = 0;
        }
        return m;
    }

    /** 点位文件里没有（或读不出）transform 时的内置换算：游戏这三张地图的参数是固定的（来源：星图项目 CBT3 的 world_area） */
    public static Transform fallbackTransform(String id) {
        Transform t = new Transform();
        if ("xinaya".equals(id)) { t.sceneSize = 2100; t.offX = 11; t.offZ = -44; t.mapSize = 8192; return t; }
        if ("fulisi".equals(id)) { t.sceneSize = 2500; t.offX = 600; t.offZ = 600; t.mapSize = 8192; return t; }
        if ("shalulu".equals(id)) { t.sceneSize = 350; t.offX = 20; t.offZ = -2.2894; t.mapSize = 2048; t.flipped = true; return t; }
        return null;
    }

    /** z4→1024、z5→2048、z6→4096、z7→8192（桌面工具瓦片是 256 像素，每级边长翻倍） */
    public static int zoomSide(int z) {
        return 256 << (z - 2);
    }

    /** 选一档 zoom：拼出来 ≤ maxSide 的最大档；没有合适的（或单图地图）返回 -1 */
    public static int pickZoom(MapEntry e, int maxSide) {
        if (e == null || !e.tiled) return -1;
        int best = -1, bestSide = -1;
        for (int z : e.zooms) {
            int side = zoomSide(z);
            if (side <= maxSide && side > bestSide) { bestSide = side; best = z; }
        }
        if (best >= 0) return best;
        int z0 = Integer.MAX_VALUE;
        for (int z : e.zooms) z0 = Math.min(z0, z);
        return z0 == Integer.MAX_VALUE ? -1 : z0;
    }

    // ------------------------------------------------------------ 本机 meta 文本

    public static String metaText(Meta m) {
        return "meta=1\n"
                + "id=" + m.id + "\n"
                + "pkg=" + m.pkg + "\n"
                + "side=" + m.side + "\n"
                + "texturePx=" + m.texturePx + "\n"
                + "sceneSize=" + m.sceneSize + "\n"
                + "offX=" + m.offX + "\n"
                + "offZ=" + m.offZ + "\n"
                + "flipped=" + (m.flipped ? 1 : 0) + "\n"
                + "mmScale=" + m.mmScale + "\n"
                + "calibrated=" + (m.calibrated ? 1 : 0) + "\n"
                + "referenceOnly=" + (m.referenceOnly ? 1 : 0) + "\n";
    }

    public static Meta parseMeta(String text) {
        Meta m = new Meta();
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq).trim(), v = line.substring(eq + 1).trim();
            try {
                if (k.equals("id")) m.id = v;
                else if (k.equals("pkg")) m.pkg = v;
                else if (k.equals("side")) m.side = Integer.parseInt(v);
                else if (k.equals("texturePx")) m.texturePx = Integer.parseInt(v);
                else if (k.equals("sceneSize")) m.sceneSize = Double.parseDouble(v);
                else if (k.equals("offX")) m.offX = Double.parseDouble(v);
                else if (k.equals("offZ")) m.offZ = Double.parseDouble(v);
                else if (k.equals("flipped")) m.flipped = "1".equals(v) || "true".equalsIgnoreCase(v);
                else if (k.equals("mmScale")) m.mmScale = Double.parseDouble(v);
                else if (k.equals("calibrated")) m.calibrated = "1".equals(v) || "true".equalsIgnoreCase(v);
                else if (k.equals("referenceOnly")) m.referenceOnly = "1".equals(v) || "true".equalsIgnoreCase(v);
            } catch (Exception ignored) { }
        }
        // 兼容旧版 meta：旧格式没有 calibrated 字段，sceneSize 有效即视为已校准。
        if (!text.contains("calibrated=")) m.calibrated = m.sceneSize > 0;
        return m;
    }

    // ------------------------------------------------------------ 8 位平面

    public static byte[] to8(Plane p) {
        byte[] b = new byte[p.w * p.h];
        for (int i = 0; i < b.length; i++) {
            float v = p.v[i];
            int x = v < 0 ? 0 : v > 255 ? 255 : Math.round(v);
            b[i] = (byte) x;
        }
        return b;
    }

    public static Plane from8(byte[] b, int w, int h) {
        float[] v = new float[w * h];
        for (int i = 0; i < v.length && i < b.length; i++) v[i] = b[i] & 0xFF;
        return new Plane(w, h, v);
    }
}
