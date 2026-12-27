package com.azp.defog.vision;

/**
 * 一块取到的画面：ARGB 像素 + 它在整屏里的位置。
 *
 * 取帧只取「需要的那一块」（见 Roi），不再每次把整屏解成 Bitmap：
 * 1080×2400 的整屏一张 10 MB，取一小条只要几十 KB，省的是内存分配和 GC，对游戏更友好。
 * srcW / srcH 是整屏尺寸，识别算法需要知道「这一块在整屏的哪里」时用（比如地图定位）。
 */
public final class Frame {

    public final int[] px;          // ARGB，按行排列
    public final int w, h;          // 这一块自己的尺寸
    public final int srcW, srcH;    // 整屏尺寸
    public final int x0, y0;        // 这一块左上角在整屏里的位置

    /** 整屏接近全黑（受保护画面 / 息屏 / 投屏只共享了单个应用）。由取帧那一层在整屏上抽样得出。 */
    public boolean fullBlack;
    public long time;               // 取帧时间（毫秒）
    public String source = "";      // 来源说明，如 "sc-raw"

    /**
     * 整屏的低分辨率缩略图（点抽样，不是平均）：只有「sampleWidth() > 0」的任务到期时才有。
     * 它自己就是一个 Frame：w/h 是缩略图的尺寸，srcW/srcH 是整屏尺寸，x0=y0=0。
     */
    public Frame small;

    public Frame(int[] px, int w, int h, int srcW, int srcH, int x0, int y0) {
        this.px = px; this.w = w; this.h = h;
        this.srcW = srcW; this.srcH = srcH;
        this.x0 = x0; this.y0 = y0;
    }

    /** 自己就是整屏 */
    public static Frame whole(int[] px, int w, int h) {
        return new Frame(px, w, h, w, h, 0, 0);
    }

    /**
     * 缩略图的步长：让缩略图宽度接近 sampleW，至少 1。
     * 所有取帧路线（原始像素 / PNG / 投屏）都用这一个函数和下面的取点规则，同一个画面得到逐点相同的缩略图，
     * 这样「在 PNG 截图上录下来的界面特征」可以拿去和「原始像素路线取到的缩略图」比较。
     */
    public static int stepFor(int srcW, int sampleW) {
        return Math.max(1, Math.round(srcW / (float) Math.max(1, sampleW)));
    }

    /** 缩略图的宽、高 */
    public static int smallW(int srcW, int step) { return Math.max(1, srcW / step); }

    /** 缩略图第 i 个点对应整屏的坐标（取每个 step×step 小块的中心） */
    public static int smallPos(int i, int step) { return i * step + step / 2; }

    /** 只有缩略图、没有原尺寸区域的 Frame：crop() 一律返回 null，任务要用缩略图得走 small */
    public static Frame sampledOnly(Frame small) {
        Frame f = new Frame(new int[0], 0, 0, small.srcW, small.srcH, 0, 0);
        f.small = small;
        f.fullBlack = small.fullBlack;
        f.time = small.time;
        f.source = small.source;
        return f;
    }

    /** 从整屏 ARGB 数组（w×h）按 step 点抽样出缩略图（自检和电脑上的回归工具用；手机上各路线直接按行抽） */
    public static Frame sampleWhole(int[] px, int w, int h, int step) {
        int sw = smallW(w, step), sh = smallW(h, step);
        int[] out = new int[sw * sh];
        for (int y = 0; y < sh; y++) {
            int sy = smallPos(y, step);
            for (int x = 0; x < sw; x++) out[y * sw + x] = px[sy * w + smallPos(x, step)];
        }
        return new Frame(out, sw, sh, w, h, 0, 0);
    }

    /** 按整屏像素坐标 {x, y, 宽, 高} 裁一块；不在本帧范围内返回 null。刚好等于本帧就直接返回本帧。 */
    public Frame crop(int[] r) {
        int rx = r[0] - x0, ry = r[1] - y0, rw = r[2], rh = r[3];
        if (rw <= 0 || rh <= 0 || rx < 0 || ry < 0 || rx + rw > w || ry + rh > h) return null;
        if (rx == 0 && ry == 0 && rw == w && rh == h) return this;
        int[] out = new int[rw * rh];
        for (int y = 0; y < rh; y++) {
            System.arraycopy(px, (ry + y) * w + rx, out, y * rw, rw);
        }
        Frame f = new Frame(out, rw, rh, srcW, srcH, r[0], r[1]);
        f.fullBlack = fullBlack;
        f.time = time;
        f.source = source;
        return f;
    }

    public Frame crop(Roi roi) {
        return crop(roi.rect(srcW, srcH));
    }

    /** 抽样判断这一块是不是几乎全黑（亮度 > 16 的采样点不到 2%） */
    public boolean looksBlack() {
        return blackRatio(px, w, h);
    }

    static boolean blackRatio(int[] px, int w, int h) {
        int bright = 0, total = 0;
        for (int yy = 0; yy < 16; yy++) {
            for (int xx = 0; xx < 16; xx++) {
                int p = px[Math.min(h - 1, (yy * h) / 16 + h / 32) * w + Math.min(w - 1, (xx * w) / 16 + w / 32)];
                int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
                if ((r + g + b) / 3 > 16) bright++;
                total++;
            }
        }
        return bright * 100 / Math.max(1, total) < 2;
    }
}
