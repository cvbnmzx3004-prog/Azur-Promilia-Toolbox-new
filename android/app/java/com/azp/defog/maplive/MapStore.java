package com.azp.defog.maplive;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Environment;

import com.azp.defog.mapnav.DirPackSource;
import com.azp.defog.mapnav.MapPack;
import com.azp.defog.mapnav.PackScan;
import com.azp.defog.mapnav.PackSource;
import com.azp.defog.mapnav.Plane;
import com.azp.defog.mapnav.PointsExport;
import com.azp.defog.mapnav.PointsFile;
import com.azp.defog.mapnav.ZipPackSource;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 地图包导入器：把「普罗米利亚星图」项目（压缩包或文件夹，来自文件管理器选择或收件目录 /sdcard/反虚化备份/地图/）
 * 只取需要的部分——旧版 maps/cbt3-<版本>/ 的底图与 data/official/*-worldmap.json，或新版构建包的
 * resources/app/maps/<数据集>/tex_minimap_*.webp 与 data/<数据集>/tc-*.js；按数据集导入全部地图，不再固定三张。
 * 解码成 8 位亮度平面、彩色缩略图和压缩点位，存到 /sdcard/反虚化备份/地图/工作目录/<数据集>/。
 * 检查与扫描在纯 Java 的 PackScan；这里只负责解码图片和写文件。不整包解压，exe 不进入索引或导入目录，也不把底图塞进 APK（游戏素材只留在用户本机）。
 */
public final class MapStore {

    /** 用户放 zip / 解压目录的地方 */
    public static File inbox() {
        return new File(Environment.getExternalStorageDirectory(), "反虚化备份/地图");
    }

    /**
     * 导入后的工作文件夹：/sdcard/反虚化备份/地图/工作目录/<版本>/（1.3.0023 起）。
     * 旧版本放在 App 私有目录 files/maps，升级后第一次调用这里时把旧的搬过来（不覆盖新目录里已有的文件）。
     */
    public static File root(Context c) {
        File r = new File(inbox(), "工作目录");
        if (!r.isDirectory()) r.mkdirs();
        migrateLegacy(c, r);
        return r;
    }

    private static boolean legacyMigrated;

    /** 旧版工作目录 files/maps → 新的 /反虚化备份/地图/工作目录。搬完删旧目录；失败保留旧文件，下次再试 */
    private static synchronized void migrateLegacy(Context c, File to) {
        if (legacyMigrated || !to.isDirectory()) return;
        File old = new File(c.getFilesDir(), "maps");
        if (!old.isDirectory()) { legacyMigrated = true; return; }
        try {
            File[] olds = old.listFiles();
            if (olds != null) for (File f : olds) {
                if (f.getName().startsWith(".stage-")) continue;
                File dst = new File(to, f.getName());
                if (!dst.exists()) copyRec(f, dst);
            }
            rmrf(old);
            legacyMigrated = true;
        } catch (Throwable ignored) { }
    }

    private static void copyRec(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.isDirectory() && !dst.mkdirs()) throw new IOException("建不了目录：" + dst);
            File[] fs = src.listFiles();
            if (fs != null) for (File f : fs) copyRec(f, new File(dst, f.getName()));
        } else {
            File parent = dst.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            InputStream in = new FileInputStream(src);
            try {
                FileOutputStream out = new FileOutputStream(dst);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                } finally { out.close(); }
            } finally { in.close(); }
        }
    }

    public static final class Item {
        public MapPack.Meta meta;
        public File plane;
    }

    // ------------------------------------------------------------ 读取已导入

    public static List<Item> list(Context c) {
        List<Item> out = new ArrayList<>();
        File r = root(c);
        File[] pkgs = r.listFiles();
        if (pkgs == null) return out;
        for (File p : pkgs) {
            if (!p.isDirectory() || p.getName().startsWith(".")) continue;
            File[] fs = p.listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                if (!f.getName().endsWith(".meta")) continue;
                try {
                    MapPack.Meta m = MapPack.parseMeta(readText(f, 4096));
                    File plane = new File(p, m.id + ".8b");
                    if (m.id.isEmpty() || m.side <= 0 || !m.calibrated || m.referenceOnly ||
                            !plane.isFile() || plane.length() != (long) m.side * m.side) continue;
                    if (m.texturePx > 0 && m.side * 2 < m.texturePx) continue;   // 旧的低分辨率导入（z5）：真机匹配不上，忽略，等用户重新导入
                    if (m.pkg.isEmpty()) m.pkg = p.getName();
                    Item it = new Item();
                    it.meta = m;
                    it.plane = plane;
                    out.add(it);
                } catch (Throwable ignored) { }
            }
        }
        Collections.sort(out, new Comparator<Item>() {
            @Override public int compare(Item a, Item b) {
                return a.meta.id.compareTo(b.meta.id);
            }
        });
        return out;
    }

    /** 8 位平面文件的原样内容（side×side 字节）：大地图校准建频谱用，不用展开成浮点 */
    public static byte[] loadPlane8(Item it) throws IOException {
        byte[] b = readAll(it.plane);
        if (b.length != it.meta.side * it.meta.side) throw new IOException("平面大小不对：" + it.plane);
        return b;
    }

    public static Plane loadPlane(Item it) throws IOException {
        byte[] b = readAll(it.plane);
        if (b.length != it.meta.side * it.meta.side) throw new IOException("平面大小不对：" + it.plane);
        return MapPack.from8(b, it.meta.side, it.meta.side);
    }

    public static void deleteAll(Context c) {
        rmrf(root(c));
    }

    // ------------------------------------------------------------ 导入

    /** 导入进度回调（在导入线程上调用，界面要自己切线程） */
    public interface Progress {
        void on(String text);
    }

    /** 一次导入的结果 */
    public static final class Outcome {
        public int maps, pointFiles, points;
        public String error = "";
        public final List<String> lines = new ArrayList<>();
        public boolean ok() { return error.isEmpty() && maps > 0; }
    }

    /** 「普罗米利亚星图」项目地址和授权，写进导入目录里的「来源与许可.txt」 */
    static final String SOURCE_URL = "https://github.com/licy18/promilia-map-tool";

    static String licenseNote(PackScan.Result sc, long now) {
        StringBuilder sb = new StringBuilder();
        sb.append("这个目录是「蓝色星原·工具箱」从你选择的「普罗米利亚星图」项目导入的，只保存在这台手机上，工具不会上传、不会分发。\n\n");
        sb.append("来源：").append(SOURCE_URL).append("\n");
        sb.append("数据集：").append(sc.version).append("（").append(sc.label).append("）\n");
        sb.append("导入时间：").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(new java.util.Date(now))).append("\n\n");
        sb.append("· 点位数据（points/*.pts）：来自该项目整理的点位，采用 CC BY-NC 4.0（署名、非商业性使用）。\n");
        sb.append("  署名：「普罗米利亚星图」项目；本机的 .pts 是把原 JSON 压缩成文本格式（只留坐标、分类、名字、可捕捉奇波名单），属于修改。\n");
        sb.append("  不要把这些点位数据用于商业用途，也不要把导入出来的文件再分发。\n");
        sb.append("· 底图（*.8b / *.png）：游戏《蓝色星原：旅谣》的地图素材，版权属于游戏运营方，这里只在本机用于定位，不随工具分发。\n");
        sb.append("· 项目的程序代码是 MIT 许可，这里没有使用它的代码。\n");
        if (!sc.licenseText.isEmpty()) sb.append("\n---- 原项目 LICENSE-DATA.md 开头 ----\n").append(sc.licenseText).append("\n");
        return sb.toString();
    }

    /**
     * 把已经扫描通过的星图项目导入到工具的工作文件夹（/sdcard/反虚化备份/地图/工作目录/<版本>/）：
     *   <id>.8b + .meta   定位用的 8 位亮度平面
     *   <id>.png          浮窗 / 全屏同步页上色用的彩色缩略图（≤2048²）
     *   points/<id>.pts   点位（压缩后的文本）
     *   来源与许可.txt
     * 先写进临时目录，三张地图全部成功才换掉旧的；中途失败（解码出错、空间不够）旧的导入原样保留。
     */
    public static Outcome importPack(Context c, PackSource src, PackScan.Result sc, Progress pg) {
        Outcome out = new Outcome();
        if (sc == null || !sc.ok()) { out.error = sc == null ? "没有扫描结果" : sc.summary(); return out; }
        File root = root(c);
        root.mkdirs();
        File[] olds = root.listFiles();
        if (olds != null) for (File o : olds) if (o.getName().startsWith(".stage-")) rmrf(o);   // 上次中断留下的
        String pkg = sc.version.isEmpty() ? "pkg" + System.currentTimeMillis() : sc.version;
        File stage = new File(root, ".stage-" + pkg);
        File points = new File(stage, "points");
        if (!points.mkdirs() && !points.isDirectory()) { out.error = "建不了目录：" + stage; return out; }
        int step = 0, total = 0;
        for (PackScan.MapInfo m : sc.maps.values()) if (m.complete) total++;
        try {
            for (PackScan.MapInfo m : sc.maps.values()) {
                if (!m.complete) continue;
                step++;
                String head = "正在导入 " + m.name + "（" + step + "/" + total + "）";
                if (pg != null) pg.on(head + "：底图……");
                byte[] plane; int[] color = null; int cside = 0;
                int side = m.side;
                if (m.tiled) {
                    plane = new byte[side * side];
                    boolean wantColor = side >= 1024;
                    cside = Math.min(2048, side);
                    int cf = wantColor ? Math.max(1, side / cside) : 1;
                    if (wantColor) color = new int[cside * cside];
                    int n = m.tileFiles.size();
                    for (int i = 0; i < n; i++) {
                        int[] xy = m.tileXY.get(i);
                        InputStream in = src.open(m.tileFiles.get(i));
                        if (!readTile(in, plane, side, (xy[0] - m.minX) * 256, (xy[1] - m.minY) * 256, color, cside, cf)) {
                            out.error = m.name + "：瓦片 " + m.tileFiles.get(i) + " 解码失败（文件可能损坏），请重新下载 / 解压星图项目后再选择";
                            rmrf(stage);
                            return out;
                        }
                        if (pg != null && (i % 32 == 31 || i == n - 1)) pg.on(head + "：底图 " + (i + 1) + "/" + n);
                    }
                } else {
                    plane = decodeImage(src.open(m.pngPath));
                    if (plane == null) { out.error = m.name + "：" + m.pngPath + " 解码失败（文件可能损坏），请重新下载 / 解压星图项目后再选择"; rmrf(stage); return out; }
                    side = (int) Math.round(Math.sqrt(plane.length));
                }
                MapPack.Meta meta = MapPack.metaFrom(m.id, pkg, m.transform, side);
                meta.referenceOnly = m.referenceOnly;
                write(new File(stage, m.id + ".8b"), plane);
                write(new File(stage, m.id + ".meta"), MapPack.metaText(meta).getBytes(StandardCharsets.UTF_8));
                try {
                    byte[] png = m.tiled ? (color != null ? pngFromColor(color, cside) : null) : colorPngFromStream(src.open(m.pngPath));
                    if (png != null && png.length > 0) write(new File(stage, m.id + ".png"), png);
                } catch (Throwable ignored) { }
                out.maps++;
                out.lines.add(m.name + "：" + side + "²" +
                        (meta.calibrated ? "，每像素 " + String.format("%.2f", meta.unitsPerPx()) + " 世界单位"
                                : "，坐标待校准（已保存底图与点位）") +
                        (m.referenceOnly ? "，仅参考图" : ""));
                if (m.hasPoints) {
                    if (pg != null) pg.on(head + "：点位……");
                    java.io.Writer w = new java.io.OutputStreamWriter(new FileOutputStream(new File(points, m.id + ".pts")), StandardCharsets.UTF_8);
                    try {
                        InputStream in = src.open(m.worldPath);
                        try {
                            String license = "点位数据来自「普罗米利亚星图」项目（" + SOURCE_URL + "），CC BY-NC 4.0，非商业使用；已压缩为文本格式";
                            PointsExport.Stats st = m.pointsJs
                                    ? PointsExport.exportDesktopJs(in, w, license, m.id)
                                    : PointsExport.export(in, w, license);
                            out.pointFiles++; out.points += st.points;
                            out.lines.add("  点位 " + st.text());
                        } finally { in.close(); }
                    } finally { w.close(); }
                }
            }
            write(new File(stage, "来源与许可.txt"), licenseNote(sc, System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8));
            // 全部成功：换掉旧导入
            File[] cur = root.listFiles();
            if (cur != null) for (File o : cur) if (o.isDirectory() && !o.getName().startsWith(".stage-")) rmrf(o);
            File dest = new File(root, pkg);
            if (!stage.renameTo(dest)) { out.error = "放不进工作文件夹：" + dest; rmrf(stage); out.maps = 0; }
        } catch (Throwable t) {
            out.error = "导入出错：" + (t instanceof OutOfMemoryError ? "内存不足（" + t + "）" : String.valueOf(t));
            out.maps = 0;
            rmrf(stage);
        }
        return out;
    }

    /** 读某张已导入地图的点位文件；没有或读不出返回 null（以后做怪群热力图时用） */
    public static PointsFile loadPoints(Item it) {
        File f = new File(new File(it.plane.getParentFile(), "points"), it.meta.id + ".pts");
        if (!f.isFile()) return null;
        try {
            InputStream in = new FileInputStream(f);
            return PointsFile.read(in);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 旧入口：扫描收件目录（/sdcard/反虚化备份/地图/）里的 *.zip 与已解压目录，导入第一个通过检查的星图项目。
     * 返回 0 = 没导入任何东西（原因写在 log）。和「从文件管理器选择」走同一套检查与导入。
     */
    public static int importInbox(Context c, List<String> log) {
        File inbox = inbox();
        if (!inbox.isDirectory() && !inbox.mkdirs()) {
            log.add("建不了收件目录：" + inbox);
            return 0;
        }
        File[] fs = inbox.listFiles();
        if (fs == null) { log.add("收件目录读不了"); return 0; }
        List<PackSource> cands = new ArrayList<>();
        List<File> zips = new ArrayList<>();
        for (File f : fs) if (f.isFile() && f.getName().toLowerCase().endsWith(".zip")) zips.add(f);
        Collections.sort(zips, new Comparator<File>() {
            @Override public int compare(File a, File b) { return b.getName().compareToIgnoreCase(a.getName()); }
        });
        for (File z : zips) cands.add(new ZipPackSource(z));
        for (File f : fs) if (f.isDirectory() && !f.getName().startsWith(".") && !"工作目录".equals(f.getName())) cands.add(new DirPackSource(f));
        if (cands.isEmpty()) {
            log.add("收件目录是空的：把星图项目源码包或 Windows 构建包 ZIP 放进去：" + inbox);
            return 0;
        }
        for (PackSource s : cands) {
            try {
                PackScan.Result sc = PackScan.scan(s);
                if (!sc.ok()) { log.add(s.label() + "：" + sc.errors.get(0)); continue; }
                Outcome o = importPack(c, s, sc, null);
                if (o.ok()) { log.addAll(o.lines); log.add("已从 " + s.label() + " 导入 " + o.maps + " 张地图"); return o.maps; }
                log.add(s.label() + "：" + o.error);
            } catch (Throwable t) {
                log.add(s.label() + " 导入失败：" + t);
            } finally {
                try { s.close(); } catch (Throwable ignored) { }
            }
        }
        if (log.isEmpty()) log.add("没有找到可用的星图项目（需要旧版 maps/cbt3-*/manifest.json，或新版 maps/<版本>/tex_minimap_*.webp）");
        return 0;
    }

    // ------------------------------------------------------------ 一个瓦片 / 一张单图 → 8 位亮度

    /** 读一个 256×256 瓦片到平面 (ox, oy) 处；画面是 ARGB，按 Rec.601 亮度（和 Plane.fromArgb 一致） */
    private static boolean readTile(InputStream in, byte[] plane, int side, int ox, int oy, int[] color, int cside, int cf) {
        Bitmap bmp = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            bmp = BitmapFactory.decodeStream(in, null, o);
            if (bmp == null || bmp.getWidth() != 256 || bmp.getHeight() != 256) return false;
            int[] px = new int[256 * 256];
            bmp.getPixels(px, 0, 256, 0, 0, 256, 256);
            for (int y = 0; y < 256; y++) {
                int py = oy + y;
                if (py < 0 || py >= side) continue;
                for (int x = 0; x < 256; x++) {
                    int pxx = ox + x;
                    if (pxx < 0 || pxx >= side) continue;
                    int c = px[y * 256 + x];
                    float v = 0.299f * ((c >> 16) & 255) + 0.587f * ((c >> 8) & 255) + 0.114f * (c & 255);
                    plane[py * side + pxx] = (byte) Math.round(v);
                }
            }
            if (color != null && cf >= 1) {
                int outN = 256 / cf;
                int bx = ox / cf, by = oy / cf;
                for (int cyi = 0; cyi < outN; cyi++) {
                    int dy = by + cyi;
                    if (dy < 0 || dy >= cside) continue;
                    for (int cxi = 0; cxi < outN; cxi++) {
                        int dx = bx + cxi;
                        if (dx < 0 || dx >= cside) continue;
                        int r = 0, g = 0, b = 0, n = 0;
                        for (int yy = 0; yy < cf; yy++) {
                            int row = (cyi * cf + yy) * 256;
                            for (int xx = 0; xx < cf; xx++) {
                                int c = px[row + cxi * cf + xx];
                                r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++;
                            }
                        }
                        color[dy * cside + dx] = 0xFF000000 | ((r / n) << 16) | ((g / n) << 8) | (b / n);
                    }
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            try { if (bmp != null) bmp.recycle(); } catch (Throwable ignored) { }
        }
    }

    /** 彩色缩略图 → PNG 字节（1024² ARGB） */
    private static byte[] pngFromColor(int[] px, int side) {
        try {
            Bitmap b = Bitmap.createBitmap(px, side, side, Bitmap.Config.ARGB_8888);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, bo);
            b.recycle();
            return bo.toByteArray();
        } catch (Throwable t) { return null; }
    }

    /** 单图彩色显示：解码成 ≤1024² 的 Bitmap 再压 PNG（原图不动，只给界面上色） */
    /** 先读取压缩图片字节，再读取尺寸并按需采样解码，避免 8192² WebP 原图占用约 256 MB 位图内存。 */
    private static Bitmap decodeSampled(InputStream in, int maxSide) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (bytes.size() + n > 64 * 1024 * 1024) return null;
                bytes.write(buf, 0, n);
            }
            byte[] data = bytes.toByteArray();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (Math.max(bounds.outWidth / sample, bounds.outHeight / sample) > maxSide) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            opts.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
        }
    }

    private static byte[] colorPngFromStream(InputStream in) {
        Bitmap bmp = null;
        try {
            bmp = decodeSampled(in, 2048);
            if (bmp == null) return null;
            int w = bmp.getWidth(), h = bmp.getHeight();
            if (w != h) return null;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bo);
            return bo.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (bmp != null) bmp.recycle(); } catch (Throwable ignored) { }
        }
    }

    /** 单图：按需采样解码到 ≤4096，再转换为 8 位亮度平面。 */
    private static byte[] decodeImage(InputStream in) {
        Bitmap bmp = null;
        try {
            bmp = decodeSampled(in, MapPack.MAX_SIDE);
            if (bmp == null) return null;
            int w = bmp.getWidth(), h = bmp.getHeight();
            if (w != h) return null;
            int[] px = new int[w * h];
            bmp.getPixels(px, 0, w, 0, 0, w, h);
            byte[] plane = new byte[w * h];
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                float v = 0.299f * ((c >> 16) & 255) + 0.587f * ((c >> 8) & 255) + 0.114f * (c & 255);
                plane[i] = (byte) Math.round(v);
            }
            return plane;
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (bmp != null) bmp.recycle(); } catch (Throwable ignored) { }
        }
    }

    // ------------------------------------------------------------ 小工具

    private static String readText(File f, int max) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, got = 0;
            while (got < max && (n = in.read(buf)) > 0) {
                int take = Math.min(n, max - got);
                bo.write(buf, 0, take);
                got += take;
            }
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private static byte[] readAll(File f) throws IOException {
        long len = f.length();
        if (len > 64L * 1024 * 1024) throw new IOException("文件太大：" + f);
        byte[] b = new byte[(int) len];
        InputStream in = new FileInputStream(f);
        try {
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            return b;
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private static void write(File f, byte[] b) throws IOException {
        File tmp = new File(f.getAbsolutePath() + ".tmp");
        FileOutputStream fo = new FileOutputStream(tmp);
        try { fo.write(b); } finally { fo.close(); }
        if (f.exists()) f.delete();
        if (!tmp.renameTo(f)) throw new IOException("写不了 " + f);
    }

    private static void rmrf(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] fs = f.listFiles();
            if (fs != null) for (File x : fs) rmrf(x);
        }
        f.delete();
    }
}
