package com.azp.defog.vision;

/**
 * 解析 `screencap`（不带 -p）输出的原始像素。
 *
 * 为什么要它：`screencap -p` 要在设备端把整屏压成 PNG（吃 CPU），这边再解码成整屏 Bitmap（吃内存）。
 * 原始输出没有压缩这一步，而且这里只把「需要的那一块」转成 int[]，整屏不进 Bitmap。
 *
 * 输出格式：12 字节头（宽、高、像素格式，各 4 字节小端），Android 14 起头里多一个 4 字节的色彩空间，
 * 后面是 RGBA 像素。头是 12 还是 16 字节，靠「剩余长度恰好是 高×4 的整数倍」来判断，不靠系统版本号。
 * 不认识的格式（比如宽色域的 FP16 / 1010102）、长度对不上、被截断，都返回错误，调用方退回 PNG 路线。
 * 纯 Java，没有 android 依赖，自检里用合成数据测过。
 */
public final class RawScreencap {

    private RawScreencap() { }

    public static final class Parsed {
        public Frame frame;         // 成功：覆盖所有请求区域外接矩形的那一块
        public String error;        // 失败：原因
        public int w, h, format, header, stride;
    }

    private static final int FMT_RGBA_8888 = 1;
    private static final int FMT_RGBX_8888 = 2;
    private static final int FMT_BGRA_8888 = 5;

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }

    /**
     * @param b    stdout 字节
     * @param n    有效长度
     * @param rois 需要的区域（比例）；null 或空 = 整屏
     */
    public static Parsed parse(byte[] b, int n, Roi[] rois) {
        return parse(b, n, rois, 0);
    }

    /**
     * @param sampleW &gt; 0 时另外抽一张整屏缩略图放进 frame.small（宽度约 sampleW，点抽样，只读几万个点）。
     *                此时 rois 为空表示「不需要原尺寸区域」，frame 只带缩略图（Frame.sampledOnly）；
     *                sampleW = 0 时 rois 为空仍表示整屏，和以前一样。
     */
    public static Parsed parse(byte[] b, int n, Roi[] rois, int sampleW) {
        Parsed p = new Parsed();
        if (b == null || n < 16) {
            p.error = "原始输出太短（" + n + " 字节）";
            return p;
        }
        int w = le32(b, 0), h = le32(b, 4), fmt = le32(b, 8);
        p.w = w; p.h = h; p.format = fmt;
        if (w < 64 || h < 64 || w > 16384 || h > 16384) {
            p.error = "头部的宽高不合理（" + w + "x" + h + "，格式 " + fmt + "），不是原始截图";
            return p;
        }
        if (fmt != FMT_RGBA_8888 && fmt != FMT_RGBX_8888 && fmt != FMT_BGRA_8888) {
            p.error = "像素格式 " + fmt + " 暂不支持（只认 RGBA/RGBX/BGRA 8888）";
            return p;
        }
        int hdr = -1, stride = 0;
        for (int cand = 12; cand <= 16; cand += 4) {
            long rest = (long) n - cand;
            if (rest <= 0 || rest % ((long) h * 4) != 0) continue;
            long s = rest / ((long) h * 4);
            if (s >= w && s <= (long) w + 4096) { hdr = cand; stride = (int) s; break; }
        }
        if (hdr < 0) {
            p.error = "长度对不上（" + n + " 字节，宽 " + w + " 高 " + h + "），可能被截断";
            return p;
        }
        p.header = hdr;
        p.stride = stride;

        boolean noRois = rois == null || rois.length == 0;
        boolean bgra = fmt == FMT_BGRA_8888;
        Frame f;
        if (noRois && sampleW > 0) {
            f = null;                                   // 只要缩略图
        } else {
            int[] rect;
            if (noRois) {
                rect = new int[]{0, 0, w, h};
            } else {
                int[][] rs = new int[rois.length][];
                for (int i = 0; i < rois.length; i++) rs[i] = rois[i].rect(w, h);
                rect = Roi.union(rs);
            }
            int rw = rect[2], rh = rect[3];
            int[] px = new int[rw * rh];
            for (int y = 0; y < rh; y++) {
                int src = hdr + ((rect[1] + y) * stride + rect[0]) * 4;
                int dst = y * rw;
                for (int x = 0; x < rw; x++, src += 4) {
                    int c0 = b[src] & 0xFF, c1 = b[src + 1] & 0xFF, c2 = b[src + 2] & 0xFF;
                    int r = bgra ? c2 : c0, bl = bgra ? c0 : c2;
                    px[dst + x] = 0xFF000000 | (r << 16) | (c1 << 8) | bl;
                }
            }
            f = new Frame(px, rw, rh, w, h, rect[0], rect[1]);
        }
        if (sampleW > 0) {
            int step = Frame.stepFor(w, sampleW);
            int sw = Frame.smallW(w, step), sh = Frame.smallW(h, step);
            int[] sp = new int[sw * sh];
            for (int y = 0; y < sh; y++) {
                int rowBase = hdr + Frame.smallPos(y, step) * stride * 4;
                for (int x = 0; x < sw; x++) {
                    int src = rowBase + Frame.smallPos(x, step) * 4;
                    int c0 = b[src] & 0xFF, c1 = b[src + 1] & 0xFF, c2 = b[src + 2] & 0xFF;
                    int r = bgra ? c2 : c0, bl = bgra ? c0 : c2;
                    sp[y * sw + x] = 0xFF000000 | (r << 16) | (c1 << 8) | bl;
                }
            }
            Frame small = new Frame(sp, sw, sh, w, h, 0, 0);
            if (f == null) f = Frame.sampledOnly(small); else f.small = small;
        }
        f.fullBlack = sampleBlack(b, hdr, stride, w, h, bgra);
        if (f.small != null) f.small.fullBlack = f.fullBlack;
        p.frame = f;
        return p;
    }

    /**
     * 解析只读到开头若干行的原始输出（`screencap | head -c N`）。布局沿用上一次整屏解析的结果，
     * 头部对不上（旋转 / 分辨率变了）或行数不够就返回带 error 的结果，调用方改取整屏。
     */
    public static Parsed parseTop(byte[] b, int n, Roi[] rois, Parsed full) {
        Parsed p = new Parsed();
        int w = full.w, h = full.h, hdr = full.header, stride = full.stride;
        if (b == null || n < hdr || le32(b, 0) != w || le32(b, 4) != h || le32(b, 8) != full.format) {
            p.error = "部分取帧：头部和上次整屏不一致";
            return p;
        }
        int[][] rs = new int[rois.length][];
        for (int i = 0; i < rois.length; i++) rs[i] = rois[i].rect(w, h);
        int[] rect = Roi.union(rs);
        int bottom = rect[1] + rect[3];
        if ((long) n < hdr + (long) bottom * stride * 4) {
            p.error = "部分取帧：行数不够（" + n + " 字节）";
            return p;
        }
        boolean bgra = full.format == FMT_BGRA_8888;
        int rw = rect[2], rh = rect[3];
        int[] px = new int[rw * rh];
        for (int y = 0; y < rh; y++) {
            int src = hdr + ((rect[1] + y) * stride + rect[0]) * 4;
            int dst = y * rw;
            for (int x = 0; x < rw; x++, src += 4) {
                int c0 = b[src] & 0xFF, c1 = b[src + 1] & 0xFF, c2 = b[src + 2] & 0xFF;
                int r = bgra ? c2 : c0, bl = bgra ? c0 : c2;
                px[dst + x] = 0xFF000000 | (r << 16) | (c1 << 8) | bl;
            }
        }
        p.frame = new Frame(px, rw, rh, w, h, rect[0], rect[1]);
        p.frame.fullBlack = p.frame.looksBlack();
        p.w = w; p.h = h; p.format = full.format; p.header = hdr; p.stride = stride;
        return p;
    }

    /** 这些区域最靠下到第几行；部分取帧要读这么多行 */
    public static int bottomRow(Roi[] rois, int w, int h) {
        int bottom = 0;
        for (Roi roi : rois) { int[] r = roi.rect(w, h); bottom = Math.max(bottom, r[1] + r[3]); }
        return bottom;
    }

    /** 整屏抽样 16×16 个点判断是不是全黑（和 Frame.looksBlack 同一套标准），不用先转成像素数组 */
    private static boolean sampleBlack(byte[] b, int hdr, int stride, int w, int h, boolean bgra) {
        int bright = 0, total = 0;
        for (int yy = 0; yy < 16; yy++) {
            for (int xx = 0; xx < 16; xx++) {
                int x = Math.min(w - 1, (xx * w) / 16 + w / 32);
                int y = Math.min(h - 1, (yy * h) / 16 + h / 32);
                int o = hdr + (y * stride + x) * 4;
                int s = (b[o] & 0xFF) + (b[o + 1] & 0xFF) + (b[o + 2] & 0xFF);   // 求和与通道顺序无关
                if (s / 3 > 16) bright++;
                total++;
            }
        }
        return bright * 100 / Math.max(1, total) < 2;
    }
}
