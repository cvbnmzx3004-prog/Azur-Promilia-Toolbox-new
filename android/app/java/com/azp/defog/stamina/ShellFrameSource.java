package com.azp.defog.stamina;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.azp.defog.Shell;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.RawScreencap;
import com.azp.defog.vision.Roi;

/**
 * 用 Shizuku（或 root）执行 screencap 取整屏。
 *
 * 和 1.3G 的区别：
 *   · 不再让 screencap 把文件写进本工具的私有目录（shell 身份写不进去，之前一直悄悄失败）；
 *     改成 `screencap -p` 直接输出到 stdout，用二进制通道原样取回；
 *   · 每一步失败都带着原因返回（没输出 / 不是 PNG / 解码失败 / 命令异常），不再静默 return；
 *   · 画面就是屏幕当前方向的真实内容，不存在「竖屏画布里套着横屏游戏」的黑边问题。
 *
 * 必须在后台线程调用。
 */
public final class ShellFrameSource {

    private ShellFrameSource() { }

    public static final class Shot {
        public Bitmap bmp;      // 成功时非空，调用方负责 recycle
        public String error;    // 失败时非空
        public int w, h;
        public long ms;        // screencap 到解码完的耗时
    }

    // ------------------------------------------------------------ 1.3.0012：按区域取帧

    /** 一次取帧的结果：只含需要的那一块（Frame），不是整屏 Bitmap */
    public static final class Grab {
        public Frame frame;     // 成功时非空
        public String error;    // 失败时非空
        public String how = ""; // "raw" 原始像素 / "png" 压缩截图
        public String note;     // 值得记一笔的事（例如原始路线不可用、已退回 PNG），没有就是 null
        public long ms;         // 取帧 + 解码总耗时
        public int w, h;        // 整屏尺寸
    }

    /** 原始路线连续失败这么多次，就在本次监测里不再尝试（避免每次都白跑一趟再退回 PNG） */
    private static final int RAW_GIVE_UP = 3;
    private static int rawFails = 0;
    private static boolean rawOff = false;

    /** 每次启动监测时调用：重新给原始路线一次机会（用户可能换了系统、或上次是偶发失败） */
    public static void resetRaw() {
        rawFails = 0;
        rawOff = false;
        layout = null;
    }

    /** 上一次整屏解析出的布局；有了它，只要屏幕上半部分时就可以只读开头那些行 */
    private static volatile RawScreencap.Parsed layout;

    /**
     * 取 rois 所需的区域。
     *   · 默认走原始像素：不压缩 PNG、不解码整屏，只把需要的区域转成 int[]；
     *   · wantThumb 为 true（要存整屏缩略图）、或原始路线不可用 / 失败时，走 screencap -p（和 1.3.0011 完全一致），
     *     并且失败原因会写进 note，让取帧记录里看得到「为什么没用原始路线」。
     * 必须在后台线程调用。
     */
    public static Grab grab(Context c, Roi[] rois, boolean wantThumb) {
        return grab(c, rois, 0, wantThumb);
    }

    /** sampleW &gt; 0：另外要一张整屏缩略图（认界面用），见 Frame.small；rois 为空时只要缩略图 */
    public static Grab grab(Context c, Roi[] rois, int sampleW, boolean wantThumb) {
        Grab g = new Grab();
        long t0 = System.currentTimeMillis();
        if (!wantThumb && !rawOff) {
            String why = tryRaw(g, rois, sampleW);
            if (g.frame != null) {
                rawFails = 0;
                g.ms = System.currentTimeMillis() - t0;
                return g;
            }
            rawFails++;
            if (rawFails >= RAW_GIVE_UP) {
                rawOff = true;
                why += "；连续 " + RAW_GIVE_UP + " 次失败，本次监测不再尝试原始路线";
            }
            g.note = "原始路线失败，改用 PNG：" + why;
        }
        Shot s = capture();
        if (s.bmp == null) {
            g.error = s.error;
            return g;
        }
        try {
            if (wantThumb) FrameStore.saveThumb(c, s.bmp, true);
            g.frame = VisionRuntime.fromBitmap(s.bmp, rois, sampleW);
            g.how = "png";
            g.w = s.w;
            g.h = s.h;
        } finally {
            s.bmp.recycle();
        }
        g.frame.source = "sc-png";
        g.ms = System.currentTimeMillis() - t0;
        return g;
    }

    /** 成功返回 null 并填好 g.frame；失败返回原因 */
    private static String tryRaw(Grab g, Roi[] rois, int sampleW) {
        try {
            if (tryTop(g, rois, sampleW)) return null;
            Shell.Bin r = Shell.execBinary("screencap", 12 << 20, true);
            String errPart = r.err.length() > 0 ? "，stderr：" + clip(r.err) : "";
            if (r.out == null || r.len < 100) {
                return "screencap 没有输出（" + r.len + " 字节，exit=" + r.exit + errPart + "）";
            }
            RawScreencap.Parsed p = RawScreencap.parse(r.out, r.len, rois, sampleW);
            if (p.frame == null) return p.error + "（exit=" + r.exit + errPart + "）";
            RawScreencap.Parsed keep = new RawScreencap.Parsed();
            keep.w = p.w; keep.h = p.h; keep.format = p.format; keep.header = p.header; keep.stride = p.stride;
            layout = keep;                          // 只留布局，不持有像素
            p.frame.source = "sc-raw";
            g.frame = p.frame;
            g.how = "raw";
            g.w = p.w;
            g.h = p.h;
            return null;
        } catch (Throwable t) {
            return "执行 screencap 失败：" + t;
        }
    }

    /**
     * 要的区域都在屏幕上半部分时（小地图定位就是），用 head 只接前面那些行，管道里少传一多半数据。
     * 系统仍然截整屏；省的是传输和解析。任何对不上都返回 false，走整屏。
     */
    private static boolean tryTop(Grab g, Roi[] rois, int sampleW) throws Exception {
        RawScreencap.Parsed l = layout;
        if (l == null || sampleW > 0 || rois == null || rois.length == 0) return false;
        int rows = RawScreencap.bottomRow(rois, l.w, l.h);
        if (rows > l.h / 2) return false;
        long bytes = l.header + (long) rows * l.stride * 4;
        Shell.Bin r = Shell.execBinary("screencap | head -c " + bytes, (int) bytes + 4096, true);
        RawScreencap.Parsed p = r.out == null ? null : RawScreencap.parseTop(r.out, r.len, rois, l);
        if (p == null || p.frame == null) {
            layout = null;
            return false;
        }
        p.frame.source = "sc-raw-top";
        g.frame = p.frame;
        g.how = "raw";
        g.w = p.w;
        g.h = p.h;
        return true;
    }

    /** Shizuku 已授权或 root 可用 */
    public static boolean ready() {
        return Shell.mode == Shell.Mode.SHIZUKU || Shell.mode == Shell.Mode.ROOT;
    }

    public static Shot capture() {
        Shot s = new Shot();
        long t0 = System.currentTimeMillis();
        try {
            Shell.Bin r = Shell.execBinary("screencap -p");
            byte[] b = r.out;
            String errPart = r.err.length() > 0 ? "，stderr：" + clip(r.err) : "";
            if (b == null || b.length < 100) {
                s.error = "screencap 没有输出（" + (b == null ? 0 : b.length) + " 字节，exit=" + r.exit + errPart + "）";
                return s;
            }
            int off = findPng(b);
            if (off < 0) {
                s.error = "screencap 输出不是 PNG（" + b.length + " 字节，开头 " + hex(b, 8)
                        + "，exit=" + r.exit + errPart + "）";
                return s;
            }
            Bitmap bm = BitmapFactory.decodeByteArray(b, off, b.length - off);
            if (bm == null) {
                s.error = "PNG 解码失败（" + (b.length - off) + " 字节，exit=" + r.exit + errPart + "）";
                return s;
            }
            s.bmp = bm;
            s.w = bm.getWidth();
            s.h = bm.getHeight();
            s.ms = System.currentTimeMillis() - t0;
        } catch (Throwable t) {
            s.error = "执行 screencap 失败：" + t;
        }
        return s;
    }

    /** 在开头 4KB 里找 PNG 文件头（有的系统会在 stdout 前面多吐几个字节的警告） */
    private static int findPng(byte[] b) {
        int max = Math.min(b.length - 8, 4096);
        for (int i = 0; i <= max; i++) {
            if ((b[i] & 0xFF) == 0x89 && b[i + 1] == 'P' && b[i + 2] == 'N' && b[i + 3] == 'G'
                    && b[i + 4] == 0x0D && b[i + 5] == 0x0A && b[i + 6] == 0x1A && b[i + 7] == 0x0A) {
                return i;
            }
        }
        return -1;
    }

    private static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, b.length); i++) sb.append(String.format("%02x", b[i] & 0xFF));
        return sb.toString();
    }

    private static String clip(String s) {
        s = s.replace("\n", " ⏎ ");
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }
}
