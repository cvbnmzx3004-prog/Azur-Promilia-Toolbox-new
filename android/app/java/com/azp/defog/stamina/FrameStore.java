package com.azp.defog.stamina;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Environment;

import com.azp.defog.RunLog;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/**
 * 取到整屏画面之后的「落地」：裁出右上角条带、存条带、存整屏缩略图、清理旧文件。
 * 两条取帧路线（Shizuku 截图 / 系统投屏）共用，试截一张也走这里。
 */
public final class FrameStore {

    /** /sdcard 下的可见目录（取帧记录、条带副本、整屏缩略图） */
    public static final String PUBLIC_SUB = "反虚化备份/帧";

    /** 私有目录与可见目录里各自最多保留多少个条带 / 缩略图 */
    private static final int KEEP_STRIPS = 20;
    private static final int KEEP_THUMBS = 6;

    /** 条带范围：右侧 30% 宽、顶部 15% 高 */
    private static final float STRIP_W = 0.30f;
    private static final float STRIP_H = 0.15f;

    private FrameStore() { }

    private static SharedPreferences pref(Context c) {
        return c.getSharedPreferences(CaptureService.PREF, Context.MODE_PRIVATE);
    }

    public static File framesDir(Context c) {
        File dir = new File(c.getFilesDir(), "frames");
        dir.mkdirs();
        return dir;
    }

    private static File publicDir() {
        File dir = new File(Environment.getExternalStorageDirectory(), PUBLIC_SUB);
        if (dir.exists() || dir.mkdirs()) return dir;
        return null;
    }

    // ------------------------------------------------------------ 裁剪

    /** 右上角条带（按当前这张图的真实宽高算，横竖屏都对） */
    public static Bitmap cropStrip(Bitmap src) {
        int cw = Math.max(1, (int) (src.getWidth() * STRIP_W));
        int ch = Math.max(1, (int) (src.getHeight() * STRIP_H));
        int x = Math.max(0, src.getWidth() - cw);
        return Bitmap.createBitmap(src, x, 0, Math.min(cw, src.getWidth()), Math.min(ch, src.getHeight()));
    }

    // ------------------------------------------------------------ 条带

    /** 由像素数组存条带（识别框架给的是 Frame 像素，不是 Bitmap）。成功返回文件，失败记录原因并返回 null。 */
    public static File saveStripPixels(Context c, int[] px, int w, int h, String route) {
        Bitmap bm = null;
        try {
            bm = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
            return saveStrip(c, bm, route);
        } catch (Throwable t) {
            FrameDebug.fail(c, route, "条带转图片失败：" + t);
            return null;
        } finally {
            if (bm != null) bm.recycle();
        }
    }

    /** 存条带（私有目录 + 可见副本）。成功返回文件，失败记录原因并返回 null。 */
    public static File saveStrip(Context c, Bitmap strip, String route) {
        File tmp = null;
        try {
            File dir = framesDir(c);
            tmp = new File(dir, "strip.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            strip.compress(Bitmap.CompressFormat.PNG, 100, out);
            out.flush();
            out.close();
            if (tmp.length() < 100) {                       // 0 字节 / 极小文件 → 失败
                FrameDebug.fail(c, route, "条带 PNG 只有 " + tmp.length() + " 字节");
                tmp.delete();
                return null;
            }
            File f = new File(dir, "strip_" + System.currentTimeMillis() + ".png");
            if (!tmp.renameTo(f)) {
                tmp.delete();
                FrameDebug.fail(c, route, "条带改名失败");
                return null;
            }
            pref(c).edit().putString(CaptureService.KEY_LAST, f.getAbsolutePath()).apply();
            copyToPublic(c, f);
            trim(dir, "strip_", KEEP_STRIPS);
            return f;
        } catch (Throwable t) {
            FrameDebug.fail(c, route, "写入条带失败：" + t);
            RunLog.i("体力助手", "写入条带失败：" + t);
            if (tmp != null) tmp.delete();
            return null;
        }
    }

    private static void copyToPublic(Context c, File src) {
        try {
            File dir = publicDir();
            if (dir == null) {
                FrameDebug.fail(c, "复制", "建目录失败：" + PUBLIC_SUB);
                return;
            }
            File dst = new File(dir, src.getName());
            FileInputStream in = new FileInputStream(src);
            FileOutputStream out = new FileOutputStream(dst);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close();
            in.close();
            pref(c).edit().putString(CaptureService.KEY_PUBLIC, dst.getAbsolutePath()).apply();
            trim(dir, "strip_", KEEP_STRIPS);
        } catch (Throwable t) {
            FrameDebug.fail(c, "复制", "复制到可见目录失败：" + t);
        }
    }

    // ------------------------------------------------------------ 整屏缩略图（确认「抓到的是不是游戏」）

    /**
     * 把整屏缩小后存成 JPEG：私有目录 full_last.jpg（界面预览用），
     * alsoPublic 为 true 时再存一份 full_时间.jpg 到可见目录。
     */
    public static void saveThumb(Context c, Bitmap full, boolean alsoPublic) {
        Bitmap small = null;
        try {
            int longEdge = Math.max(full.getWidth(), full.getHeight());
            float k = longEdge > 720 ? 720f / longEdge : 1f;
            small = k < 1f
                    ? Bitmap.createScaledBitmap(full, Math.max(1, Math.round(full.getWidth() * k)),
                            Math.max(1, Math.round(full.getHeight() * k)), true)
                    : full;
            File dir = framesDir(c);
            File tmp = new File(dir, "full.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            small.compress(Bitmap.CompressFormat.JPEG, 80, out);
            out.flush();
            out.close();
            File last = new File(dir, "full_last.jpg");
            if (last.exists()) last.delete();
            if (!tmp.renameTo(last)) {
                tmp.delete();
                return;
            }
            pref(c).edit().putString(CaptureService.KEY_FULL, last.getAbsolutePath()).apply();
            if (alsoPublic) {
                File pub = publicDir();
                if (pub != null) {
                    String name = "full_" + new SimpleDateFormat("HHmmss", Locale.US).format(new Date()) + ".jpg";
                    File dst = new File(pub, name);
                    FileInputStream in = new FileInputStream(last);
                    FileOutputStream o2 = new FileOutputStream(dst);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) o2.write(buf, 0, n);
                    o2.close();
                    in.close();
                    trim(pub, "full_", KEEP_THUMBS);
                }
            }
        } catch (Throwable t) {
            FrameDebug.fail(c, "缩略图", "保存失败：" + t);
        } finally {
            if (small != null && small != full) small.recycle();
        }
    }

    public static String lastThumbPath(Context c) {
        return pref(c).getString(CaptureService.KEY_FULL, null);
    }

    // ------------------------------------------------------------ 黑屏检测

    /**
     * 整屏是不是几乎全黑。受保护的画面（FLAG_SECURE）、只共享了单个应用、息屏时都会截到全黑，
     * 记下来比悄悄存一堆黑图有用得多。
     */
    public static boolean looksBlack(Bitmap b) {
        try {
            int w = b.getWidth(), h = b.getHeight();
            int bright = 0, total = 0;
            for (int yy = 0; yy < 16; yy++) {
                for (int xx = 0; xx < 16; xx++) {
                    int px = b.getPixel(Math.min(w - 1, (xx * w) / 16 + w / 32),
                            Math.min(h - 1, (yy * h) / 16 + h / 32));
                    int r = (px >> 16) & 0xFF, g = (px >> 8) & 0xFF, bl = px & 0xFF;
                    if ((r + g + bl) / 3 > 16) bright++;
                    total++;
                }
            }
            return bright * 100 / Math.max(1, total) < 2;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------ 清理

    /** 目录里以 prefix 开头的文件只留最新的 keep 个 */
    public static void trim(File dir, final String prefix, int keep) {
        try {
            File[] fs = dir.listFiles(new java.io.FilenameFilter() {
                @Override public boolean accept(File d, String name) { return name.startsWith(prefix); }
            });
            if (fs == null || fs.length <= keep) return;
            Arrays.sort(fs, new Comparator<File>() {
                @Override public int compare(File a, File b) {
                    long x = a.lastModified(), y = b.lastModified();
                    return x < y ? -1 : (x > y ? 1 : a.getName().compareTo(b.getName()));
                }
            });
            for (int i = 0; i < fs.length - keep; i++) fs[i].delete();
        } catch (Throwable ignored) { }
    }
}
