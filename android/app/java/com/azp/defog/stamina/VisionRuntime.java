package com.azp.defog.stamina;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.Image;

import com.azp.defog.maplive.MapRunCadence;
import com.azp.defog.maplive.BigMapCadence;
import com.azp.defog.maplive.MapRuntime;
import com.azp.defog.mapnav.BigMapTask;
import com.azp.defog.mapnav.MapLocateTask;
import com.azp.defog.overlay.FloatHud;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.Roi;
import com.azp.defog.vision.SceneTask;
import com.azp.defog.vision.VisionHub;

import java.nio.ByteBuffer;

/**
 * 识别框架在 Android 这一侧的粘合层：唯一的 VisionHub、日志出口、各种画面来源 → Frame 的转换。
 *
 * 框架本体（com.azp.defog.vision）不依赖 android.*，可以在电脑上自检；
 * 凡是要碰 Bitmap / Image / Context 的东西都收在这里。
 * 现在放在 stamina 包里是因为取帧服务还在这里；将来第二个功能接进来时可以整体挪到公共包。
 *
 * 新增识别功能：写一个 VisionTask 子类，在 hub() 里 register 即可。
 */
public final class VisionRuntime {

    private static VisionHub hub;
    private static final StaminaFlow flow = new StaminaFlow();

    private VisionRuntime() { }

    public static synchronized VisionHub hub(Context c) {
        if (hub == null) {
            VisionHub h = new VisionHub();
            final StaminaTracker tracker = StaminaStore.tracker(c);
            // 体力任务和认界面任务共用 flow 的节奏：委托界面高频、战斗中低频、读数稳定低频（见 StaminaFlow）
            flow.setTickHint(new StaminaFlow.TickHint() {
                @Override public long msToNextTick(long now) {
                    StaminaState s = tracker.snapshot()[Stamina.PRIMORDIAL];
                    if (!s.hasValue() || !s.phase) return -1;        // 恢复点还没校准：不加密
                    return StaminaMath.nextPointIn(s, now);
                }
            });
            // 工具自己的游戏内浮窗会和画面一起被截进来：浮窗占着的格子，认界面时跳过（见 overlay/FloatHud）
            h.register(new SceneTask(SceneStore.bank(c), flow.cadence(), new SceneTask.MaskSource() {
                @Override public float[][] rects() { return FloatHud.maskRects(); }
            }));
            h.register(new StaminaTask(tracker, flow.cadence()));
            // 小地图定位：地图页可见 / 全屏地图同步开着时才跑（门控与节奏在 MapRuntime / MapRunCadence 里）
            MapRuntime mapRt = MapRuntime.get(c);
            MapLocateTask mapTask = new MapLocateTask(mapRt, new MapRunCadence(mapRt), mapRt);
            h.register(mapTask);
            mapRt.setTask(mapTask);
            // 大地图自动校准：看缩略图四周的米色边框，刚打开大地图时自动对齐一次（和别的任务共用取帧）
            BigMapTask bigTask = new BigMapTask(mapRt, mapRt.bigWatch(), new BigMapCadence(mapRt));
            h.register(bigTask);
            mapRt.setBigTask(bigTask);
            h.setListener(flow);
            // 新功能在这里加：h.register(new MapLocateTask(...));
            hub = h;
        }
        return hub;
    }

    /** 体力识别的节奏切换（页面上显示「当前节奏」用） */
    public static StaminaFlow flow() {
        return flow;
    }

    /** 把框架的日志接到取帧记录 */
    public static VisionHub.Log log(final Context c) {
        return new VisionHub.Log() {
            @Override public void info(String tag, String text) { FrameDebug.info(c, tag, text); }
            @Override public void fail(String tag, String text) { FrameDebug.fail(c, tag, text); }
        };
    }

    private static int[] area(int w, int h, Roi[] rois) {
        if (rois == null || rois.length == 0) return new int[]{0, 0, w, h};
        int[][] rs = new int[rois.length][];
        for (int i = 0; i < rois.length; i++) rs[i] = rois[i].rect(w, h);
        return Roi.union(rs);
    }

    /** 整屏 Bitmap → 只含 rois 外接矩形的 Frame（不回收 full，由调用方处理） */
    public static Frame fromBitmap(Bitmap full, Roi[] rois) {
        return fromBitmap(full, rois, 0);
    }

    /**
     * @param sampleW &gt; 0 时另外抽一张整屏缩略图放进 frame.small；此时 rois 为空表示不需要原尺寸区域。
     *                取点规则和原始像素路线完全一样（见 Frame.stepFor / smallPos），所以在 PNG 截图上录下来的界面特征
     *                可以和原始像素路线取到的缩略图直接比较。
     */
    public static Frame fromBitmap(Bitmap full, Roi[] rois, int sampleW) {
        int W = full.getWidth(), H = full.getHeight();
        Frame f = null;
        if (!(sampleW > 0 && (rois == null || rois.length == 0))) {
            int[] r = area(W, H, rois);
            int[] px = new int[r[2] * r[3]];
            full.getPixels(px, 0, r[2], r[0], r[1], r[2], r[3]);
            f = new Frame(px, r[2], r[3], W, H, r[0], r[1]);
        }
        if (sampleW > 0) {
            int step = Frame.stepFor(W, sampleW);
            int sw = Frame.smallW(W, step), sh = Frame.smallW(H, step);
            int[] sp = new int[sw * sh];
            int[] row = new int[W];
            for (int y = 0; y < sh; y++) {
                full.getPixels(row, 0, W, 0, Frame.smallPos(y, step), W, 1);
                for (int x = 0; x < sw; x++) sp[y * sw + x] = 0xFF000000 | row[Frame.smallPos(x, step)];
            }
            Frame small = new Frame(sp, sw, sh, W, H, 0, 0);
            if (f == null) f = Frame.sampledOnly(small); else f.small = small;
        }
        f.fullBlack = FrameStore.looksBlack(full);
        f.time = System.currentTimeMillis();
        if (f.small != null) { f.small.fullBlack = f.fullBlack; f.small.time = f.time; }
        return f;
    }

    public static Frame fromImage(Image img, Roi[] rois) {
        return fromImage(img, rois, 0);
    }

    /**
     * 系统投屏的一帧（RGBA_8888）→ Frame：直接从缓冲区里读需要的行，不再先建整屏 Bitmap。
     * 1080×2400 的整屏 Bitmap 约 10 MB，投屏路线每秒一帧，省下的主要是内存分配和 GC。
     * sampleW 的含义同 fromBitmap：只读缩略图用到的那几百行里的几百个点。
     */
    public static Frame fromImage(Image img, Roi[] rois, int sampleW) {
        Image.Plane p = img.getPlanes()[0];
        ByteBuffer buf = p.getBuffer();
        int rowStride = p.getRowStride();
        int ps = Math.max(1, p.getPixelStride());
        int W = img.getWidth(), H = img.getHeight();
        Frame f = null;
        if (!(sampleW > 0 && (rois == null || rois.length == 0))) {
            int[] r = area(W, H, rois);
            int rw = r[2], rh = r[3];
            int[] px = new int[rw * rh];
            byte[] row = new byte[rw * ps];
            for (int y = 0; y < rh; y++) {
                buf.position((r[1] + y) * rowStride + r[0] * ps);
                buf.get(row, 0, rw * ps);
                int dst = y * rw;
                for (int x = 0, o = 0; x < rw; x++, o += ps) {
                    px[dst + x] = 0xFF000000 | (row[o] & 0xFF) << 16 | (row[o + 1] & 0xFF) << 8 | (row[o + 2] & 0xFF);
                }
            }
            f = new Frame(px, rw, rh, W, H, r[0], r[1]);
        }
        if (sampleW > 0) {
            int step = Frame.stepFor(W, sampleW);
            int sw = Frame.smallW(W, step), sh = Frame.smallW(H, step);
            int[] sp = new int[sw * sh];
            byte[] row = new byte[W * ps];
            for (int y = 0; y < sh; y++) {
                buf.position(Frame.smallPos(y, step) * rowStride);
                buf.get(row, 0, W * ps);
                for (int x = 0; x < sw; x++) {
                    int o = Frame.smallPos(x, step) * ps;
                    sp[y * sw + x] = 0xFF000000 | (row[o] & 0xFF) << 16 | (row[o + 1] & 0xFF) << 8 | (row[o + 2] & 0xFF);
                }
            }
            Frame small = new Frame(sp, sw, sh, W, H, 0, 0);
            if (f == null) f = Frame.sampledOnly(small); else f.small = small;
        }
        // 整屏抽样判黑（和 FrameStore.looksBlack 同一套标准）
        int bright = 0, total = 0;
        for (int yy = 0; yy < 16; yy++) {
            for (int xx = 0; xx < 16; xx++) {
                int x = Math.min(W - 1, (xx * W) / 16 + W / 32);
                int y = Math.min(H - 1, (yy * H) / 16 + H / 32);
                int o = y * rowStride + x * ps;
                int sum = (buf.get(o) & 0xFF) + (buf.get(o + 1) & 0xFF) + (buf.get(o + 2) & 0xFF);
                if (sum / 3 > 16) bright++;
                total++;
            }
        }
        f.fullBlack = bright * 100 / Math.max(1, total) < 2;
        f.time = System.currentTimeMillis();
        f.source = "mp";
        if (f.small != null) { f.small.fullBlack = f.fullBlack; f.small.time = f.time; f.small.source = f.source; }
        return f;
    }
}
