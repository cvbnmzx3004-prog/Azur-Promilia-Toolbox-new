import com.azp.defog.mapnav.DirPackSource;
import com.azp.defog.mapnav.ExternalDocPath;
import com.azp.defog.mapnav.JsonPull;
import com.azp.defog.mapnav.PackScan;
import com.azp.defog.mapnav.PackSource;
import com.azp.defog.mapnav.PointsExport;
import com.azp.defog.mapnav.PointsFile;
import com.azp.defog.mapnav.ZipPackSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 星图导入的自检（纯 Java）：
 *   · 文件管理器链接 → 真实路径（ExternalDocPath）
 *   · 流式 JSON（JsonPull）与点位压缩（PointsExport / PointsFile）：嵌套、转义、跳过大字段
 *   · 扫描（PackScan）：压缩包 / 文件夹里三张底图是否齐全，缺了怎么报错；外面套一层目录、多个版本、分卷压缩包
 *   · 真实的 zip / 文件夹来源（ZipPackSource / DirPackSource），包括「..」越界。
 * 真实星图项目（几百 MB）上的验证见 docs/星图导入.md，它不进工具包。
 */
public class ImportTests {
    private static final String V200;
    static { StringBuilder b = new StringBuilder(); for (int i = 0; i < 200; i++) b.append('v'); V200 = b.toString(); }


    static void check(boolean ok, String what) { SelfTest.check(ok, what); }
    static void section(String s) { SelfTest.section(s); }

    // ------------------------------------------------------------ 内存里的星图项目

    static final class Mem implements PackSource {
        final String label;
        final Map<String, byte[]> files = new LinkedHashMap<String, byte[]>();
        Mem(String label) { this.label = label; }
        @Override public String label() { return label; }
        @Override public Map<String, Long> index() {
            Map<String, Long> m = new LinkedHashMap<String, Long>();
            for (Map.Entry<String, byte[]> e : files.entrySet()) m.put(e.getKey(), (long) e.getValue().length);
            return m;
        }
        @Override public InputStream open(String p) throws IOException {
            byte[] b = files.get(p);
            if (b == null) throw new IOException("没有 " + p);
            return new ByteArrayInputStream(b);
        }
        @Override public void close() { }
    }

    static byte[] png(int w, int h) {
        byte[] b = new byte[40];
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
        System.arraycopy(sig, 0, b, 0, 16);
        b[16] = (byte) (w >> 24); b[17] = (byte) (w >> 16); b[18] = (byte) (w >> 8); b[19] = (byte) w;
        b[20] = (byte) (h >> 24); b[21] = (byte) (h >> 16); b[22] = (byte) (h >> 8); b[23] = (byte) h;
        return b;
    }

    static byte[] txt(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    static String manifest(String ver, boolean fulisi, boolean shalulu) {
        StringBuilder sb = new StringBuilder("{\"packageVersion\":\"" + ver + "\",\"maps\":[");
        sb.append("{\"map\":\"xinaya\",\"nativeSize\":[8192,8192],\"zoomLevels\":[4,5,6,7]}");
        if (fulisi) sb.append(",{\"map\":\"fulisi\",\"nativeSize\":[8192,8192],\"zoomLevels\":[4,5,6,7]}");
        if (shalulu) sb.append(",{\"map\":\"shalulu\",\"nativeSize\":[2048,2048]}");
        return sb.append("]}").toString();
    }

    static String worldmap(String id, String transform) {
        return "{\"version\":1,\"mapId\":\"" + id + "\",\"sourceVersion\":\"CN-TEST\"," + transform
                + ",\"categories\":[{\"key\":\"teleport\",\"label\":\"传送点\",\"markerCategory\":\"explore\",\"count\":1},"
                + "{\"key\":\"capturable_kibo\",\"label\":\"可捕捉奇波\",\"markerCategory\":\"creature\",\"count\":1}],"
                + "\"points\":[{\"id\":\"a\",\"category\":\"teleport\",\"displayName\":\"传送点\",\"inBounds\":true,\"game\":{\"x\":1.5,\"y\":2,\"z\":-3.256}},"
                + "{\"id\":\"b\",\"category\":\"capturable_kibo\",\"displayName\":\"可捕捉奇波\",\"inBounds\":true,\"game\":{\"x\":-157.56,\"y\":1,\"z\":-277.042},"
                + "\"capture\":{\"summary\":\"飞鳐 95.45%\",\"names\":[\"飞鳐\"]}}]}";
    }

    static final String TX_XINAYA = "\"transform\":{\"mapSize\":\"8192|8192\",\"mapOffset\":\"11|-44\",\"mapRotation\":0,\"sceneSize\":\"2100|2100\"}";

    /** 一个完整的、很小的星图项目：xinaya / fulisi 各 256 张 z6 瓦片（编号 minXY.. +15），shalulu 单图 */
    static Mem pack(String prefix, String ver, int tileMin, int skipTiles, boolean withShalulu, boolean withPoints) {
        Mem m = new Mem("star.zip");
        String maps = prefix + "maps/cbt3-" + ver + "/";
        m.files.put(maps + "manifest.json", txt(manifest(ver, true, true)));
        String[] ids = {"xinaya", "fulisi"};
        for (String id : ids) {
            int k = 0;
            for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) {
                if (id.equals("fulisi") && k++ < skipTiles) continue;
                m.files.put(maps + id + "/6/tile-" + (tileMin + x) + "_" + (tileMin + y) + ".png", png(256, 256));
            }
            if (withPoints) m.files.put(prefix + "data/official/" + id + "-worldmap.json", txt(worldmap(id, TX_XINAYA)));
        }
        if (withShalulu) m.files.put(maps + "shalulu.png", png(2048, 2048));
        if (withPoints && withShalulu) m.files.put(prefix + "data/official/shalulu-worldmap.json", txt(worldmap("shalulu", "\"transform\":{\"mapSize\":\"2048|2048\",\"mapOffset\":\"20|-2.2894\",\"mapRotation\":180,\"sceneSize\":\"350|350\"}")));
        m.files.put(prefix + "LICENSE-DATA.md", txt("# 点位整理数据许可\nCC BY-NC 4.0"));
        m.files.put(prefix + "index.html", txt("<html></html>"));
        return m;
    }

    // ------------------------------------------------------------ 链接 → 路径

    static void docPaths() {
        section("文件管理器链接 → 真实路径");
        String P = "/storage/emulated/0";
        check(P.concat("/Download/x.zip").equals(ExternalDocPath.toPath(ExternalDocPath.EXTERNAL, "primary:Download/x.zip", P)), "内部存储里的文件");
        check(P.equals(ExternalDocPath.toPath(ExternalDocPath.EXTERNAL, "primary:", P)), "内部存储根目录");
        check((P + "/Download/星图").equals(ExternalDocPath.toPath(ExternalDocPath.EXTERNAL, "primary:Download/星图", P)), "中文文件夹名");
        check("/storage/1A2B-3C4D/Pkg/x.zip".equals(ExternalDocPath.toPath(ExternalDocPath.EXTERNAL, "1A2B-3C4D:Pkg/x.zip", P)), "存储卡");
        check((P + "/Documents/a.zip").equals(ExternalDocPath.toPath(ExternalDocPath.EXTERNAL, "home:a.zip", P)), "「文档」入口 home:");
        check("/storage/emulated/0/Download/x.zip".equals(ExternalDocPath.toPath(ExternalDocPath.DOWNLOADS, "raw:/storage/emulated/0/Download/x.zip", P)), "下载提供方的 raw: 路径");
        check(ExternalDocPath.toPath(ExternalDocPath.DOWNLOADS, "msf:1234", P) == null, "下载提供方的数字 ID：还原不了");
        check(ExternalDocPath.toPath("com.tencent.mm.fileprovider", "primary:x", P) == null, "别的提供方（微信等）：还原不了");
        check(ExternalDocPath.toPath(ExternalDocPath.EXTERNAL, "primary:../../data/x", P) == null, "带 .. 的路径不认");
        check(ExternalDocPath.toPath(ExternalDocPath.EXTERNAL, "weird:abc", P) == null && ExternalDocPath.toPath(ExternalDocPath.EXTERNAL, "noColon", P) == null, "不认识的卷标 / 格式");
        check(ExternalDocPath.toPath(null, "primary:a", P) == null && ExternalDocPath.toPath(ExternalDocPath.EXTERNAL, "", P) == null, "空值不报错");
    }

    // ------------------------------------------------------------ JSON / 点位

    static void json() throws Exception {
        section("流式 JSON 与点位压缩");
        String j = "{\"a\":[1,2,{\"x\":\"} ] \\\" \\\\ {\"}],\"b\":\"q\\u4e2d\\n\",\"c\":true,\"d\":-1.5e2,\"e\":null,\"f\":{\"g\":{\"h\":[[],[{}]]}},\"z\":9}";
        JsonPull r = new JsonPull(new StringReader(j));
        r.beginObject();
        String seen = ""; double z = 0; String b = ""; boolean c = false; double d = 0;
        while (r.hasNext()) {
            String k = r.nextName();
            seen += k;
            if (k.equals("b")) b = r.nextString();
            else if (k.equals("c")) c = r.nextBoolean();
            else if (k.equals("d")) d = r.nextDouble();
            else if (k.equals("z")) z = r.nextDouble();
            else r.skipValue();
        }
        r.endObject();
        check(seen.equals("abcdefz"), "按顺序读到所有名字：" + seen);
        check(b.equals("q中\n") && c && Math.abs(d + 150) < 1e-9 && z == 9, "字符串转义、布尔、科学计数法、跳过嵌套容器（里面的括号引号不会乱）");
        boolean bad = false;
        try { JsonPull p = new JsonPull(new StringReader("{\"a\":[1,2")); p.beginObject(); p.nextName(); p.skipValue(); } catch (IOException e) { bad = true; }
        check(bad, "提前结束的 JSON 抛 IOException，不死循环");
        // 大文件不爆内存：50 万个点，流式读完
        StringBuilder big = new StringBuilder("{\"points\":[");
        for (int i = 0; i < 20000; i++) { if (i > 0) big.append(','); big.append("{\"id\":\"p").append(i).append("\",\"category\":\"c\",\"inBounds\":true,\"game\":{\"x\":").append(i).append(",\"z\":2},\"raw\":{\"k\":\"").append(V200).append("\"}}"); }
        big.append("],\"categories\":[{\"key\":\"c\",\"label\":\"C\",\"markerCategory\":\"m\",\"count\":20000}]}");
        StringWriter sw = new StringWriter();
        PointsExport.Stats st = PointsExport.export(new ByteArrayInputStream(big.toString().getBytes(StandardCharsets.UTF_8)), sw, "");
        check(st.points == 20000 && sw.toString().length() < big.length() / 4, "2 万个点（带大块 raw 字段）：点位全在，输出只有原文的 1/4 不到（" + big.length() / 1024 + " KB → " + sw.toString().length() / 1024 + " KB）");

        String w = worldmap("xinaya", TX_XINAYA).replace("\"points\":[", "\"points\":[{\"id\":\"oob\",\"category\":\"teleport\",\"displayName\":\"界外\",\"inBounds\":false,\"game\":{\"x\":1,\"z\":1}},"
                + "{\"id\":\"nogame\",\"category\":\"teleport\",\"displayName\":\"没坐标\",\"inBounds\":true},"
                + "{\"id\":\"newcat\",\"category\":\"npc\",\"categoryLabel\":\"NPC\",\"displayName\":\"名字\\t带\\n控制字符\",\"inBounds\":true,\"game\":{\"x\":0,\"z\":0.004},\"raw\":{\"a\":\"}\"}},");
        sw = new StringWriter();
        st = PointsExport.export(new ByteArrayInputStream(w.getBytes(StandardCharsets.UTF_8)), sw, "CC BY-NC 4.0 test");
        check(st.points == 3 && st.skipped == 2, "界外、没有坐标的点不导出（导出 " + st.points + "，跳过 " + st.skipped + "）");
        check(st.mapId.equals("xinaya") && st.source.equals("CN-TEST") && st.categories == 3, "地图 id / 来源版本 / 分类数（点里新出现的分类会补上）");
        String out = sw.toString();
        check(out.startsWith("AZPPTS 1\n") && out.contains("license\tCC BY-NC 4.0 test\n"), "文件头与授权说明");
        int pLines = 0, badLines = 0;
        for (String ln : out.split("\n")) { if (ln.startsWith("P\t")) { pLines++; if (ln.split("\t", -1).length != 6) badLines++; } }
        check(out.contains("名字 带 控制字符") && pLines == 3 && badLines == 0, "名字里的制表符 / 换行换成空格，不破坏每行 6 列的格式");
        PointsFile pf = PointsFile.read(new ByteArrayInputStream(out.getBytes(StandardCharsets.UTF_8)));
        check(pf.n == 3 && pf.cats.size() == 3 && pf.mapId.equals("xinaya"), "读回：3 个点、3 个分类");
        check(pf.countOf("capturable_kibo") == 1 && pf.countOf("teleport") == 1 && pf.countOf("npc") == 1 && pf.countOf("none") == 0, "按分类计数");
        int kibo = -1;
        for (int i = 0; i < pf.n; i++) if (pf.cats.get(pf.cat[i]).key.equals("capturable_kibo")) kibo = i;
        check(kibo >= 0 && Math.abs(pf.x[kibo] + 157.56f) < 1e-3 && Math.abs(pf.z[kibo] + 277.04f) < 1e-3 && pf.note.get(kibo).equals("飞鳐 95.45%"), "可捕捉奇波：游戏坐标（保留 2 位小数）和概率说明");
        boolean badHead = false;
        try { PointsFile.read(new ByteArrayInputStream("hello".getBytes())); } catch (IOException e) { badHead = true; }
        check(badHead, "不是点位文件：抛 IOException");
    }

    // ------------------------------------------------------------ 扫描

    static boolean mentions(PackScan.Result r, String s) {
        for (String e : r.errors) if (e.contains(s)) return true;
        return false;
    }

    static void scan() throws Exception {
        section("扫描星图项目：底图是否齐全");
        PackScan.Result r = PackScan.scan(pack("", "2160028", 0, 0, true, true));
        check(r.ok() && r.errors.isEmpty(), "完整项目：通过");
        check(r.version.equals("2160028") && r.mapsDir.equals("maps/cbt3-2160028/") && r.root.isEmpty(), "版本、maps 目录、根");
        PackScan.MapInfo x = r.maps.get("xinaya"), f = r.maps.get("fulisi"), s = r.maps.get("shalulu");
        check(x.complete && x.tiled && x.zoom == 6 && x.side == 4096 && x.tilesHave == 256 && x.tileFiles.size() == 256, "新芽山谷：z6 4096²，256 张瓦片");
        check(f.complete && s.complete && !s.tiled && s.side == 2048, "弗利斯齐全；夏露露村是 2048² 单图");
        check(x.hasPoints && s.hasPoints && !x.transformFallback && Math.abs(x.transform.sceneSize - 2100) < 1e-9 && s.transform.flipped, "点位文件在、坐标换算读自点位文件（夏露露村 180° 翻转）");
        check(r.warnings.isEmpty() && r.licenseText.contains("CC BY-NC"), "没有警告；读到授权说明");
        check(r.summary().contains("新芽山谷（xinaya）：底图 z6 4096²，256 张瓦片齐全"), "摘要文字：" + r.summary().split("\n")[1]);

        PackScan.Result nest = PackScan.scan(pack("promilia-map-tool-desktop-v1.0.12/", "2160028", 0, 0, true, true));
        check(nest.ok() && nest.root.equals("promilia-map-tool-desktop-v1.0.12/") && nest.maps.get("fulisi").worldPath.startsWith("promilia-map-tool-desktop-v1.0.12/data/official/"), "外面套了一层目录：照样找到");
        PackScan.Result neg = PackScan.scan(pack("", "2160028", -8, 0, true, true));
        check(neg.ok() && neg.maps.get("xinaya").minX == -8, "瓦片编号从 -8 开始（负数）：摆位置用最小编号");

        PackScan.Result miss = PackScan.scan(pack("", "2160028", 0, 3, true, true));
        check(!miss.ok() && mentions(miss, "弗利斯") && mentions(miss, "缺 3 张") && !mentions(miss, "新芽山谷"), "弗利斯缺 3 张瓦片：报错并说明缺几张（" + (miss.errors.isEmpty() ? "" : miss.errors.get(0)) + "）");
        check(miss.maps.get("xinaya").complete && !miss.maps.get("fulisi").complete, "其它地图仍然标记为齐全");
        PackScan.Result noS = PackScan.scan(pack("", "2160028", 0, 0, false, true));
        check(!noS.ok() && mentions(noS, "夏露露村"), "缺夏露露村单图：报错");
        Mem noEntry = pack("", "2160028", 0, 0, true, true);
        noEntry.files.put("maps/cbt3-2160028/manifest.json", txt(manifest("2160028", false, true)));
        PackScan.Result ne = PackScan.scan(noEntry);
        check(ne.ok() && ne.maps.size() == 2 && !ne.maps.containsKey("fulisi"), "旧 manifest 只导入实际声明的地图，不再强制要求固定三张");
        Mem badTile = pack("", "2160028", 0, 0, true, true);
        badTile.files.put("maps/cbt3-2160028/xinaya/6/tile-0_0.png", txt("not a png at all, just text"));
        badTile.files.put("maps/cbt3-2160028/xinaya/6/tile-0_1.png", png(256, 256));
        PackScan.Result bt = PackScan.scan(badTile);
        check(!bt.ok() && mentions(bt, "256×256"), "抽查的瓦片文件头：不是 PNG 时报错（只抽查第一张，不逐张解码）");
        Mem wrongSize = pack("", "2160028", 0, 0, true, true);
        for (String k : new java.util.ArrayList<String>(wrongSize.files.keySet())) if (k.contains("xinaya/6/tile-")) wrongSize.files.put(k, png(128, 128));
        check(mentions(PackScan.scan(wrongSize), "256×256"), "瓦片尺寸不是 256×256：报错");
        Mem small = pack("", "2160028", 0, 0, true, true);
        small.files.put("maps/cbt3-2160028/shalulu.png", png(512, 512));
        check(mentions(PackScan.scan(small), "尺寸"), "夏露露村单图太小：报错");
        Mem gap = pack("", "2160028", 0, 0, true, true);
        gap.files.remove("maps/cbt3-2160028/xinaya/6/tile-3_3.png");
        gap.files.put("maps/cbt3-2160028/xinaya/6/tile-30_3.png", png(256, 256));
        PackScan.Result gp = PackScan.scan(gap);
        check(!gp.ok() && mentions(gp, "编号对不上"), "瓦片数够但编号不连续：报错");
        Mem noZ = pack("", "2160028", 0, 0, true, true);
        for (String k : new java.util.ArrayList<String>(noZ.files.keySet())) if (k.contains("fulisi/6/")) noZ.files.remove(k);
        check(mentions(PackScan.scan(noZ), "没有 z6"), "弗利斯没有 z6 目录：报错");

        Mem noPts = pack("", "2160028", 0, 0, true, false);
        PackScan.Result np = PackScan.scan(noPts);
        check(np.ok() && np.warnings.size() == 1 && np.maps.get("xinaya").transformFallback && Math.abs(np.maps.get("xinaya").transform.sceneSize - 2100) < 1e-9, "没有点位文件：只是警告，坐标换算用内置值");
        check(np.pointFiles() == 0 && PackScan.scan(pack("", "2160028", 0, 0, true, true)).pointFiles() == 3, "有几张地图带点位文件");
        Mem badTr = pack("", "2160028", 0, 0, true, true);
        badTr.files.put("data/official/xinaya-worldmap.json", txt("{\"mapId\":\"xinaya\"}"));
        PackScan.Result bt2 = PackScan.scan(badTr);
        check(bt2.ok() && bt2.maps.get("xinaya").transformFallback, "点位文件里读不到 transform：用内置值");

        Mem two = pack("", "100", 0, 0, true, true);
        for (Map.Entry<String, byte[]> e : new java.util.ArrayList<Map.Entry<String, byte[]>>(pack("", "2160028", 0, 0, true, true).files.entrySet())) two.files.put(e.getKey(), e.getValue());
        check(PackScan.scan(two).version.equals("2160028"), "有两个版本：取版本号大的");

        PackScan.Result empty = PackScan.scan(new Mem("a.zip"));
        check(!empty.ok() && mentions(empty, "没有任何文件"), "空压缩包：报错");
        Mem other = new Mem("random.zip"); other.files.put("readme.txt", txt("hi"));
        PackScan.Result o = PackScan.scan(other);
        check(!o.ok() && mentions(o, "不像") , "别的压缩包：提示不像星图项目");
        Mem part = new Mem("promilia-map-tool-desktop-v1.0.12.zip.001"); part.files.put("junk", txt("x"));
        check(mentions(PackScan.scan(part), "分卷"), "分卷压缩包的第一卷：提示先合并 / 解压");
        Mem oldMaps = new Mem("old.zip"); oldMaps.files.put("maps/xinaya.png", png(8, 8));
        check(mentions(PackScan.scan(oldMaps), "cbt3"), "有 maps 目录但不是 cbt3 版本：说明原因");
        Mem junk = new Mem("j.zip"); junk.files.put("maps/cbt3-1/manifest.json", txt("{not json"));
        PackScan.Result jr = PackScan.scan(junk);
        check(!jr.ok() && mentions(jr, "manifest.json 读不出来"), "manifest 损坏：报错，不抛异常");
    }

    static byte[] webp(int w, int h) {
        byte[] b = new byte[30];
        b[0]='R'; b[1]='I'; b[2]='F'; b[3]='F'; b[8]='W'; b[9]='E'; b[10]='B'; b[11]='P';
        b[12]='V'; b[13]='P'; b[14]='8'; b[15]='X';
        int ww=w-1, hh=h-1;
        b[24]=(byte)ww; b[25]=(byte)(ww>>>8); b[26]=(byte)(ww>>>16);
        b[27]=(byte)hh; b[28]=(byte)(hh>>>8); b[29]=(byte)(hh>>>16);
        return b;
    }

    static void builtPackageScan() throws Exception {
        section("新版构建包：动态发现底图 / 点位 / 投影");
        String base = "wrapper/resources/app/";
        Mem m = new Mem("built.zip");
        m.files.put(base + "maps/cn-9/tex_minimap_999000.webp", webp(2048, 2048));
        m.files.put(base + "maps/cn-9/tex_minimap_999001.webp", webp(1024, 1024));
        String registry = "{\"version\":\"9\",\"maps\":{" +
                "\"tc-999000\":{\"name\":\"测试新地图\",\"officialData\":{\"url\":\"data/cn-9/tc-999000.js\"}," +
                "\"projection\":{\"sceneSize\":[1000,1000],\"mapOffset\":[10,20],\"rotation\":0}}," +
                "\"tc-999001\":{\"name\":\"参考子图\",\"referenceOnly\":true}}}";
        m.files.put(base + "data/cn-9/map-registry.json", txt(registry));
        m.files.put(base + "data/cn-9/tc-999000.js", txt("receive"));
        PackScan.Result r = PackScan.scan(m);
        PackScan.MapInfo a = r.maps.get("999000"), b = r.maps.get("999001");
        check(r.ok() && r.builtPackage && r.maps.size() == 2, "不依赖固定地图 ID：自动发现两张新底图");
        check(a != null && a.complete && a.hasPoints && a.name.equals("测试新地图"), "registry 名称 / 底图 / 点位自动关联");
        check(a.calibrated && Math.abs(a.transform.sceneSize - 1000) < 1e-9 && a.transform.mapSize == 2048, "读取 registry projection 与原图尺寸作为坐标参数");
        check(b != null && b.complete && b.referenceOnly && !b.calibrated, "referenceOnly 底图也保存，但不伪造定位参数");

        Mem pioneer = new Mem("pioneer.zip");
        String pp = "wrapper/resources/app/";
        pioneer.files.put(pp + "maps/pioneer-10/tex_minimap_101000.webp", webp(8192, 8192));
        pioneer.files.put(pp + "maps/pioneer-10/tex_minimap_204000.webp", webp(8192, 8192));
        pioneer.files.put(pp + "maps/pioneer-10/tex_minimap_101011.webp", webp(2048, 2048));
        String preg = "{\"maps\":{" +
                "\"tc-pioneer-101000\":{\"name\":\"先遣城邦\",\"projection\":{\"sceneSize\":[2500,2500],\"mapOffset\":[600,600],\"rotation\":0}}," +
                "\"tc-pioneer-204000\":{\"name\":\"旋转地图\",\"projection\":{\"sceneSize\":[2200,2200],\"mapOffset\":[-300,400],\"rotation\":90}}," +
                "\"tc-pioneer-101011\":{\"name\":\"子区域\",\"referenceOnly\":true}}}";
        pioneer.files.put(pp + "data/pioneer-10/map-registry.json", txt(preg));
        PackScan.Result pr = PackScan.scan(pioneer);
        check(pr.ok() && pr.maps.size() == 3 && pr.maps.get("pioneer-101000").calibrated,
                "先遣服地图也能动态发现，并读取可支持的投影");
        check(!pr.maps.get("pioneer-204000").calibrated && pr.maps.get("pioneer-101011").referenceOnly,
                "不支持的旋转角度不冒险校准，参考子图单独标记");
    }

    // ------------------------------------------------------------ 真实的 zip / 文件夹来源

    static void realSources() throws Exception {
        section("zip 与文件夹来源");
        Mem m = pack("promilia-map-tool-desktop-v1.0.12/", "2160028", 0, 0, true, true);
        File tmp = Files.createTempDirectory("azp-import").toFile();
        File zip = new File(tmp, "star.zip");
        ZipOutputStream zo = new ZipOutputStream(new FileOutputStream(zip));
        for (Map.Entry<String, byte[]> e : m.files.entrySet()) {
            zo.putNextEntry(new ZipEntry(e.getKey().replace("promilia-map-tool-desktop-v1.0.12/maps", "promilia-map-tool-desktop-v1.0.12\\maps")));   // Windows 打的包用反斜杠
            zo.write(e.getValue()); zo.closeEntry();
        }
        zo.putNextEntry(new ZipEntry("promilia-map-tool-desktop-v1.0.12/maps/")); zo.closeEntry();
        zo.close();
        ZipPackSource zs = new ZipPackSource(zip);
        PackScan.Result zr = PackScan.scan(zs);
        check(zr.ok() && zr.maps.get("xinaya").tilesHave == 256 && zr.label.equals("star.zip"), "zip（含 Windows 反斜杠路径、目录项）：通过");
        InputStream in = zs.open(zr.maps.get("shalulu").pngPath);
        byte[] head = new byte[8]; in.read(head); in.close();
        check(head[1] == 'P' && head[2] == 'N', "zip 里的文件能按规范化路径打开");
        boolean none = false;
        try { zs.open("nope/x"); } catch (IOException e) { none = true; }
        check(none, "zip 里没有的文件：抛 IOException");
        zs.close();

        File dir = new File(tmp, "extracted");
        for (Map.Entry<String, byte[]> e : m.files.entrySet()) {
            File f = new File(dir, e.getKey()); f.getParentFile().mkdirs();
            Files.write(f.toPath(), e.getValue());
        }
        File outside = new File(tmp, "secret.txt"); Files.write(outside.toPath(), txt("secret"));
        DirPackSource ds = new DirPackSource(dir);
        PackScan.Result dr = PackScan.scan(ds);
        check(dr.ok() && dr.root.equals("promilia-map-tool-desktop-v1.0.12/") && dr.maps.get("fulisi").tilesHave == 256, "文件夹（选的是上一层）：通过");
        boolean esc = false;
        try { ds.open("../secret.txt"); } catch (IOException e) { esc = true; }
        check(esc, "文件夹来源不让 .. 跳出所选文件夹");
        check(PackScan.readText(ds, dr.maps.get("xinaya").worldPath, 100000).contains("\"mapId\""), "读文本");
        PackScan.Result sub = PackScan.scan(new DirPackSource(new File(dir, "promilia-map-tool-desktop-v1.0.12")));
        check(sub.ok() && sub.root.isEmpty(), "文件夹（选的就是项目根）：通过");
        PackScan.Result wrong = PackScan.scan(new DirPackSource(new File(dir, "promilia-map-tool-desktop-v1.0.12/maps/cbt3-2160028/xinaya")));
        check(!wrong.ok(), "选到更深的子文件夹（只有瓦片）：报错，让重新选");
        for (File f : tmp.listFiles()) rm(f);
        tmp.delete();
    }

    static void rm(File f) {
        File[] fs = f.listFiles();
        if (fs != null) for (File x : fs) rm(x);
        f.delete();
    }

    public static void run() throws Exception {
        docPaths();
        json();
        scan();
        builtPackageScan();
        realSources();
    }
}
