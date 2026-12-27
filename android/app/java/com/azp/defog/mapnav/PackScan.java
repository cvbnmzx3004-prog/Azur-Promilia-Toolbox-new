package com.azp.defog.mapnav;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 看一眼「普罗米利亚星图」项目（压缩包或文件夹）里有没有本工具需要的东西，不解码任何图片、不复制任何文件。
 *
 * 支持两种输入：
 *   · 旧版源码 / 桌面包：maps/cbt3-<版本>/manifest.json，按 manifest 实际列出的全部地图导入
 *     （z6 PNG 瓦片或单图 + data/official/<id>-worldmap.json）；不再强制固定三张地图。
 *   · 新版 Windows 构建包：按数据集动态发现 resources/app/maps/<数据集>/tex_minimap_<区域ID>.webp，
 *     读取 data/<数据集>/map-registry.json 的名称 / 点位路径 / 投影 / referenceOnly，
 *     点位来自 data/<数据集>/tc-*.js（Base64 + Gzip JSON）；正式服与先遣服各自选择最新数据集并一起导入。
 * 压缩包外面套一层目录（promilia-map-tool-desktop-v1.0.12/…）、文件夹选的是上一层，都能找到。
 * 返回的 Result 只读；ok() 为 false 时 errors 里是给用户看的原因，提示重新选择。纯 Java。
 */
public final class PackScan {

    private PackScan() { }

    public static final String[] REQUIRED = {"xinaya", "fulisi", "shalulu"};
    public static final String[] NAMES = {"新芽山谷", "弗利斯", "夏露露村"};

    public static String nameOf(String id) {
        for (int i = 0; i < REQUIRED.length; i++) if (REQUIRED[i].equals(id)) return NAMES[i];
        return id;
    }

    public static final class MapInfo {
        public String id = "", name = "";
        public boolean inManifest, tiled, complete, hasPoints, transformFallback, pointsJs;
        public boolean calibrated, referenceOnly;
        public int zoom = -1, side, tilesHave, tilesNeed;
        public long pointsBytes;
        public String problem = "";
        /** 瓦片目录（带 /）或单图路径，相对来源根 */
        public String tilePath = "", pngPath = "", worldPath = "";
        public MapPack.Transform transform;
        /** 瓦片文件的完整相对路径与它们的 (x, y) 编号，以及编号的最小值（导入时用来摆位置） */
        public final List<String> tileFiles = new ArrayList<String>();
        public final List<int[]> tileXY = new ArrayList<int[]>();
        public int minX, minY;

        public String line() {
            StringBuilder sb = new StringBuilder(name).append("（").append(id).append("）：");
            if (!complete) return sb.append("✗ ").append(problem).toString();
            sb.append(tiled ? "底图 z" + zoom + " " + side + "²，" + tilesHave + " 张瓦片齐全" : "底图单图 " + side + "²");
            sb.append(hasPoints ? " · 点位文件 " + mb(pointsBytes) : " · 没有点位文件");
            if (transformFallback) sb.append(" · 未取得坐标投影参数");
            else if (calibrated) sb.append(" · 坐标已校准");
            if (referenceOnly) sb.append(" · 仅参考图，不参与定位");
            return sb.toString();
        }
    }

    public static final class Result {
        public String label = "", root = "", mapsDir = "", version = "";
        public boolean builtPackage;
        public MapPack.Manifest manifest;
        public String licenseText = "";
        public final Map<String, MapInfo> maps = new LinkedHashMap<String, MapInfo>();
        public final List<String> errors = new ArrayList<String>();
        public final List<String> warnings = new ArrayList<String>();

        public boolean ok() { return errors.isEmpty(); }

        public int pointFiles() {
            int n = 0;
            for (MapInfo m : maps.values()) if (m.complete && m.hasPoints) n++;
            return n;
        }

        /** 给确认弹窗 / 错误弹窗的多行说明 */
        public String summary() {
            StringBuilder sb = new StringBuilder();
            if (!version.isEmpty()) sb.append(builtPackage ? "星图项目构建包 " : "星图项目 cbt3-").append(version).append("（").append(label).append("）\n");
            for (MapInfo m : maps.values()) sb.append(m.line()).append('\n');
            for (String w : warnings) sb.append("⚠ ").append(w).append('\n');
            for (String e : errors) sb.append("✗ ").append(e).append('\n');
            return sb.toString().trim();
        }
    }

    static String mb(long b) {
        return b >= 1048576 ? String.format("%.1f MB", b / 1048576.0) : Math.max(1, b / 1024) + " KB";
    }

    // ------------------------------------------------------------ 扫描

    public static Result scan(PackSource src) throws IOException {
        Result r = new Result();
        r.label = src.label();
        Map<String, Long> idx = src.index();
        if (idx.isEmpty()) {
            r.errors.add("这里面没有任何文件（压缩包是空的，或这个文件夹读不到内容）。");
            return r;
        }
        // 1. 找 manifest：…/maps/cbt3-<版本>/manifest.json，多个取版本号最大的
        String best = null; long bestV = Long.MIN_VALUE;
        boolean anyMaps = false;
        for (String p : idx.keySet()) {
            if (p.startsWith("maps/") || p.contains("/maps/")) anyMaps = true;
            if (!p.endsWith("/manifest.json")) continue;
            String[] seg = p.split("/");
            if (seg.length < 3) continue;
            String ver = seg[seg.length - 2], maps = seg[seg.length - 3];
            if (!maps.equals("maps") || !ver.startsWith("cbt3-")) continue;
            long v = verNum(ver.substring(5));
            if (best == null || v > bestV) { best = p; bestV = v; }
        }
        if (best == null) {
            // 新版 Windows 构建包：resources/app/maps/<cn-version>/tex_minimap_<area>.webp
            // 点位以 window.TCMapData.receive(...) 包装的 Base64 + Gzip JSON 保存。
            if (scanBuiltPackage(src, idx, r)) return r;
            String lower = src.label().toLowerCase();
            if (lower.matches(".*\\.(zip\\.0*1|z01|7z\\.0*1|part0*1\\.rar|r00)$") || lower.matches(".*\\.\\d{3}$")) {
                r.errors.add("这是分卷压缩包的一部分，里面看不到完整内容。请先把所有分卷合并 / 解压成一个完整的 zip 或文件夹，再选择它。");
            } else if (anyMaps) {
                r.errors.add("找到了 maps 目录，但没有可识别的星图数据：需要旧版 maps/cbt3-*/manifest.json，或新版 resources/app/maps/<数据集>/tex_minimap_<区域ID>.webp。");
            } else {
                r.errors.add("没有找到可导入的地图数据：这不像「普罗米利亚星图」项目。请选择星图项目源码包、Windows 构建包 zip，或解压后的文件夹。");
            }
            return r;
        }
        int mi = best.length() - "manifest.json".length();
        r.mapsDir = best.substring(0, mi);                                  // …/maps/cbt3-xxx/
        r.root = r.mapsDir.substring(0, r.mapsDir.length() - ("maps/" + best.split("/")[best.split("/").length - 2] + "/").length());
        r.version = best.split("/")[best.split("/").length - 2].substring(5);
        try {
            r.manifest = MapPack.parseManifest(readText(src, best, 2 << 20));
        } catch (Throwable t) {
            r.errors.add("manifest.json 读不出来（" + t.getMessage() + "）：文件可能损坏，请重新下载 / 解压星图项目。");
            return r;
        }
        if (!r.manifest.version.isEmpty()) r.version = r.manifest.version;
        if (r.manifest.maps.isEmpty()) {
            r.errors.add("manifest.json 里没有任何地图。");
            return r;
        }

        // 2. 按 manifest 实际列出的地图逐张扫描，不再要求固定三张地图。
        for (MapPack.MapEntry e : r.manifest.maps) {
            if (e == null || e.id == null || e.id.trim().isEmpty()) continue;
            MapInfo mp = new MapInfo();
            mp.id = e.id;
            mp.name = nameOf(e.id);
            mp.inManifest = true;
            mp.tiled = e.tiled;
            r.maps.put(mp.id, mp);
            checkBase(src, idx, r, mp, e);
            if (!mp.complete) r.errors.add(mp.name + "（" + mp.id + "）：" + mp.problem);
            checkPoints(src, idx, r, mp);
            mp.calibrated = mp.transform != null && mp.transform.sceneSize > 0;
        }
        int noPts = 0;
        for (MapInfo m : r.maps.values()) if (m.complete && !m.hasPoints) noPts++;
        if (noPts > 0) r.warnings.add(noPts + " 张地图没有点位文件；底图仍可导入。");
        // 授权说明（点位数据 CC BY-NC 4.0）
        String lic = r.root + "LICENSE-DATA.md";
        if (idx.containsKey(lic)) {
            try { r.licenseText = readText(src, lic, 3000).trim(); } catch (Throwable ignored) { }
        }
        return r;
    }

    private static String legacyId(String area) {
        if ("100000".equals(area)) return "xinaya";
        if ("101000".equals(area)) return "fulisi";
        if ("200000".equals(area)) return "shalulu";
        return area;
    }

    private static String legacyName(String area, Object registryMap) {
        String n = registryName(registryMap);
        if (!n.isEmpty()) return n;
        return nameOf(legacyId(area));
    }

    private static String registryName(Object mapObject) {
        if (!(mapObject instanceof Map)) return "";
        Object n = ((Map<?, ?>) mapObject).get("name");
        return n instanceof String ? ((String) n).trim() : "";
    }

    /** 新版构建包：从数据集目录枚举全部 tex_minimap_<区域ID>.webp。 */
    @SuppressWarnings("unchecked")
    private static boolean scanBuiltPackage(PackSource src, Map<String, Long> idx, Result r) throws IOException {
        Map<String, String> datasets = new LinkedHashMap<String, String>();
        for (String path : idx.keySet()) {
            String marker = "/maps/";
            int k = path.indexOf(marker);
            if (k < 0 && path.startsWith("maps/")) k = -1;
            else if (k < 0) continue;
            String rest = k < 0 ? path.substring("maps/".length()) : path.substring(k + marker.length());
            int slash = rest.indexOf('/');
            if (slash <= 0) continue;
            String dataset = rest.substring(0, slash);
            String tail = rest.substring(slash + 1);
            if (!tail.matches("(?i)tex_minimap_[0-9]+\\.webp")) continue;
            String prefix = k < 0 ? "" : path.substring(0, k + 1);
            datasets.put(dataset, prefix);
        }
        if (datasets.isEmpty()) return false;

        // 同一渠道只取版本号最新的数据集，但正式服、先遣服分别保留，避免漏掉其中一套地图。
        Map<String, String> selected = new LinkedHashMap<String, String>();
        Map<String, Long> selectedVersions = new LinkedHashMap<String, Long>();
        for (String d : datasets.keySet()) {
            String family = d.startsWith("cn-") ? "cn" : d.startsWith("pioneer-") ? "pioneer" : d;
            long v = verNum(d.replaceFirst("^[^-]+-", ""));
            Long old = selectedVersions.get(family);
            if (old == null || v > old) {
                selected.put(family, d);
                selectedVersions.put(family, v);
            }
        }
        if (selected.isEmpty()) return false;

        r.builtPackage = true;
        StringBuilder versions = new StringBuilder();
        int noPts = 0, uncalibrated = 0, refs = 0;
        for (String chosen : selected.values()) {
            String prefix = datasets.get(chosen);
            if (versions.length() > 0) versions.append(" + ");
            versions.append(chosen);
            if (r.root.isEmpty()) {
                r.root = prefix;
                r.mapsDir = prefix + "maps/" + chosen + "/";
            }
            scanBuiltDataset(src, idx, r, chosen, prefix);
        }
        r.version = versions.toString();
        if (r.maps.isEmpty()) return false;
        for (MapInfo m : r.maps.values()) {
            if (m.complete && !m.hasPoints) noPts++;
            if (m.complete && !m.calibrated) uncalibrated++;
            if (m.referenceOnly) refs++;
        }
        if (noPts > 0) r.warnings.add(noPts + " 张底图没有对应点位 JS；底图仍可导入。");
        if (uncalibrated > 0) r.warnings.add(uncalibrated + " 张地图缺少当前工具可用的坐标投影参数：底图和点位会保存，但不会用于自动定位，避免坐标错位。");
        if (refs > 0) r.warnings.add(refs + " 张地图被上游标记为 referenceOnly：会保存资源，但不参与定位。");
        return true;
    }

    /** 扫描一个数据集目录：从 registry 取名称 / 点位路径 / 投影，从实际 WebP 文件枚举地图。 */
    @SuppressWarnings("unchecked")
    private static void scanBuiltDataset(PackSource src, Map<String, Long> idx, Result r,
                                         String chosen, String prefix) throws IOException {
        Map<String, Object> registryMaps = new LinkedHashMap<String, Object>();
        String registryPath = prefix + "data/" + chosen + "/map-registry.json";
        if (idx.containsKey(registryPath)) {
            try {
                Object root = MapPack.parse(readText(src, registryPath, 4 << 20));
                if (root instanceof Map) {
                    Object maps = ((Map<String, Object>) root).get("maps");
                    if (maps instanceof Map) registryMaps = (Map<String, Object>) maps;
                }
            } catch (Throwable t) {
                r.warnings.add(chosen + " 的 map-registry.json 无法解析，将使用文件名识别地图；部分地图名称或坐标参数可能缺失。");
            }
        }

        String marker = "/maps/" + chosen + "/";
        String directMarker = "maps/" + chosen + "/";
        List<String> images = new ArrayList<String>();
        for (String path : idx.keySet()) {
            int k = path.indexOf(marker);
            String tail;
            if (k >= 0) tail = path.substring(k + marker.length());
            else if (path.startsWith(directMarker)) tail = path.substring(directMarker.length());
            else continue;
            if (tail.matches("(?i)tex_minimap_[0-9]+\\.webp") && idx.get(path) != null && idx.get(path) > 0)
                images.add(path);
        }
        java.util.Collections.sort(images);
        boolean pioneer = chosen.startsWith("pioneer-");
        for (String image : images) {
            String file = image.substring(image.lastIndexOf('/') + 1);
            java.util.regex.Matcher im = java.util.regex.Pattern.compile("(?i)tex_minimap_([0-9]+)\\.webp").matcher(file);
            if (!im.matches()) continue;
            String area = im.group(1);
            String registryKey = pioneer ? "tc-pioneer-" + area : "tc-" + area;
            Object reg = registryMaps.get(registryKey);
            String id = pioneer ? "pioneer-" + area : (chosen.startsWith("cn-") ? legacyId(area) : area);
            MapInfo mp = new MapInfo();
            mp.id = id;
            mp.name = legacyName(area, reg);
            if (mp.name == null || mp.name.isEmpty() || mp.name.equals(area)) mp.name = "地图 " + area;
            mp.inManifest = reg != null;
            mp.pngPath = image;
            mp.tiled = false;

            int imageSide = 0;
            try {
                int[] wh = imageSize(src, image);
                if (wh == null || wh[0] != wh[1] || wh[0] < 1024) {
                    mp.problem = "新版 WebP 底图尺寸无效（应为至少 1024×1024 的正方形）";
                    r.errors.add(mp.name + "（" + id + "）：" + mp.problem);
                    r.maps.put(id, mp);
                    continue;
                }
                imageSide = wh[0];
                mp.side = Math.min(wh[0], MapPack.MAX_SIDE);
                mp.complete = true;
            } catch (Throwable t) {
                mp.problem = "读取新版 WebP 底图失败：" + t.getMessage();
                r.errors.add(mp.name + "（" + id + "）：" + mp.problem);
                r.maps.put(id, mp);
                continue;
            }

            String point = null;
            if (reg instanceof Map) {
                Object od = ((Map<String, Object>) reg).get("officialData");
                if (od instanceof Map) {
                    Object url = ((Map<String, Object>) od).get("url");
                    if (url instanceof String) {
                        String rel = ((String) url).split("\\?", 2)[0];
                        String candidate = rel.startsWith("/") ? rel.substring(1) : prefix + rel;
                        if (idx.containsKey(candidate)) point = candidate;
                    }
                }
                mp.referenceOnly = Boolean.TRUE.equals(((Map<String, Object>) reg).get("referenceOnly"));
                mp.transform = MapPack.parseProjection(reg);
            }
            if (point == null) {
                String pointName = pioneer ? "tc-pioneer-" + area + ".js" : "tc-" + area + ".js";
                String candidate = prefix + "data/" + chosen + "/" + pointName;
                if (idx.containsKey(candidate)) point = candidate;
                if (point == null) {
                    String tail = "/data/" + chosen + "/" + pointName;
                    for (String path : idx.keySet()) if (path.endsWith(tail)) { point = path; break; }
                }
            }
            if (point != null && idx.get(point) != null && idx.get(point) > 0) {
                mp.worldPath = point;
                mp.hasPoints = true;
                mp.pointsJs = true;
                mp.pointsBytes = idx.get(point);
            }

            if (mp.transform == null && !pioneer && chosen.startsWith("cn-"))
                mp.transform = MapPack.fallbackTransform(id);
            if (mp.transform != null && mp.transform.mapSize <= 0) mp.transform.mapSize = imageSide;
            mp.calibrated = mp.transform != null && mp.transform.sceneSize > 0;
            mp.transformFallback = !mp.calibrated;
            r.maps.put(id, mp);
        }
    }

    /** 读取 PNG 或新版 WebP 的尺寸。新版地图 WebP 使用 VP8X 容器头。 */
    public static int[] imageSize(PackSource src, String path) throws IOException {
        int[] png = pngSize(src, path);
        if (png != null) return png;
        InputStream in = src.open(path);
        try {
            byte[] h = new byte[30];
            int got = 0, n;
            while (got < h.length && (n = in.read(h, got, h.length - got)) > 0) got += n;
            if (got < 30 || h[0] != 'R' || h[1] != 'I' || h[2] != 'F' || h[3] != 'F' ||
                    h[8] != 'W' || h[9] != 'E' || h[10] != 'B' || h[11] != 'P') return null;
            if (h[12] == 'V' && h[13] == 'P' && h[14] == '8' && h[15] == 'X') {
                int w = 1 + (h[24] & 255) + ((h[25] & 255) << 8) + ((h[26] & 255) << 16);
                int ht = 1 + (h[27] & 255) + ((h[28] & 255) << 8) + ((h[29] & 255) << 16);
                return w > 0 && ht > 0 ? new int[]{w, ht} : null;
            }
            return null;
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    private static void checkBase(PackSource src, Map<String, Long> idx, Result r, MapInfo mp, MapPack.MapEntry e) {
        try {
            if (e.tiled) {
                int z = MapPack.pickZoom(e, MapPack.MAX_SIDE);
                if (z < 0) { mp.problem = "manifest 里没有可用的瓦片级别"; return; }
                mp.zoom = z; mp.side = MapPack.zoomSide(z);
                int grid = mp.side / 256;
                mp.tilesNeed = grid * grid;
                mp.tilePath = r.mapsDir + mp.id + "/" + z + "/";
                int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, n = 0;
                String sample = null;
                for (Map.Entry<String, Long> f : idx.entrySet()) {
                    String p = f.getKey();
                    if (!p.startsWith(mp.tilePath) || f.getValue() == 0) continue;
                    int[] xy = parseTile(p.substring(mp.tilePath.length()));
                    if (xy == null) continue;
                    n++; if (sample == null) sample = p;
                    mp.tileFiles.add(p); mp.tileXY.add(xy);
                    minX = Math.min(minX, xy[0]); minY = Math.min(minY, xy[1]);
                    maxX = Math.max(maxX, xy[0]); maxY = Math.max(maxY, xy[1]);
                }
                mp.tilesHave = n;
                mp.minX = minX; mp.minY = minY;
                if (n == 0) { mp.problem = "没有 z" + z + " 的底图瓦片（找不到 " + mp.tilePath + "）。星图项目要带完整的 maps 目录"; return; }
                if (n < mp.tilesNeed) { mp.problem = "z" + z + " 底图瓦片不全：有 " + n + " 张，需要 " + mp.tilesNeed + " 张（缺 " + (mp.tilesNeed - n) + " 张）"; return; }
                if (n != mp.tilesNeed || maxX - minX + 1 != grid || maxY - minY + 1 != grid) {
                    mp.problem = "z" + z + " 瓦片的编号对不上 " + grid + "×" + grid + " 的网格（有 " + n + " 张）"; return;
                }
                int[] wh = pngSize(src, sample);
                if (wh == null || wh[0] != 256 || wh[1] != 256) { mp.problem = "瓦片文件不是 256×256 的 PNG（" + sample + "）：文件可能损坏"; return; }
                mp.complete = true;
            } else {
                mp.pngPath = r.mapsDir + mp.id + ".png";
                Long sz = idx.get(mp.pngPath);
                if (sz == null || sz == 0) { mp.problem = "没有单图 " + mp.id + ".png（找不到 " + mp.pngPath + "）"; return; }
                int[] wh = pngSize(src, mp.pngPath);
                if (wh == null) { mp.problem = mp.id + ".png 不是有效的 PNG：文件可能损坏"; return; }
                if (wh[0] != wh[1] || wh[0] < 1024) { mp.problem = mp.id + ".png 的尺寸 " + wh[0] + "×" + wh[1] + " 不对（应是方形、至少 1024）"; return; }
                mp.side = Math.min(wh[0], MapPack.MAX_SIDE);
                mp.complete = true;
            }
        } catch (Throwable t) {
            mp.problem = "读取出错：" + t.getMessage();
            mp.complete = false;
        }
    }

    private static void checkPoints(PackSource src, Map<String, Long> idx, Result r, MapInfo mp) {
        String want = r.root + "data/official/" + mp.id + "-worldmap.json";
        String path = idx.containsKey(want) ? want : null;
        if (path == null) {
            String tail = "data/official/" + mp.id + "-worldmap.json";
            for (String p : idx.keySet()) if (p.endsWith("/" + tail)) { path = p; break; }
        }
        MapPack.Transform tr = null;
        if (path != null) {
            mp.worldPath = path; mp.hasPoints = true; mp.pointsBytes = idx.get(path);
            try { tr = MapPack.parseTransform(readText(src, path, 16384)); } catch (Throwable ignored) { }
        }
        if (tr == null) { tr = MapPack.fallbackTransform(mp.id); mp.transformFallback = true; }
        mp.transform = tr;
        mp.calibrated = tr != null && tr.sceneSize > 0;
    }

    // ------------------------------------------------------------ 小工具

    /** 瓦片文件名 tile-X_Y.png（X、Y 可为负，如 tile--1_-2.png） */
    public static int[] parseTile(String name) {
        int k = name.indexOf("tile-");
        if (k < 0 || !name.endsWith(".png") || name.indexOf('/') >= 0) return null;
        String s = name.substring(k + 5, name.length() - 4);
        int u = s.indexOf('_', 1);
        if (u <= 0) return null;
        try { return new int[]{Integer.parseInt(s.substring(0, u)), Integer.parseInt(s.substring(u + 1))}; }
        catch (NumberFormatException e) { return null; }
    }

    static long verNum(String v) {
        long n = 0; boolean any = false;
        for (int i = 0; i < v.length() && i < 18; i++) {
            char c = v.charAt(i);
            if (c >= '0' && c <= '9') { n = n * 10 + (c - '0'); any = true; } else break;
        }
        return any ? n : 0;
    }

    /** 读 PNG 文件头里的宽高；不是 PNG 返回 null */
    public static int[] pngSize(PackSource src, String path) throws IOException {
        InputStream in = src.open(path);
        try {
            byte[] h = new byte[24];
            int got = 0, n;
            while (got < 24 && (n = in.read(h, got, 24 - got)) > 0) got += n;
            if (got < 24) return null;
            byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
            for (int i = 0; i < 8; i++) if (h[i] != sig[i]) return null;
            int w = (h[16] & 255) << 24 | (h[17] & 255) << 16 | (h[18] & 255) << 8 | (h[19] & 255);
            int ht = (h[20] & 255) << 24 | (h[21] & 255) << 16 | (h[22] & 255) << 8 | (h[23] & 255);
            if (w <= 0 || ht <= 0) return null;
            return new int[]{w, ht};
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    public static String readText(PackSource src, String path, int max) throws IOException {
        InputStream in = src.open(path);
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, got = 0;
            while (got < max && (n = in.read(buf, 0, Math.min(buf.length, max - got))) > 0) { bo.write(buf, 0, n); got += n; }
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }
}
