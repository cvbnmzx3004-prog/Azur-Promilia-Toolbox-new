package com.azp.defog.mapnav;

import com.azp.defog.vision.Cadence;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.Outcome;
import com.azp.defog.vision.Roi;
import com.azp.defog.vision.SceneGrid;
import com.azp.defog.vision.VisionTask;

/**
 * 大地图自动校准的「眼睛」：和别的任务共用同一次取帧，只要整屏缩略图（约 400 宽），
 * 看四周有没有大地图特有的米色边框（BigMapDetector）。判断「要不要校准」交给 BigMapWatch，
 * 真正的取整屏 + 对齐由 Host 在后台线程完成（只读屏幕，不点游戏）。
 *
 * 只在地图页可见 / 全屏同步开着、游戏在前台时工作（节奏由 BigMapCadence 决定，不工作时 10 分钟才问一次）。
 */
public final class BigMapTask extends VisionTask {

    public interface Host {
        /** 现在要不要看（和小地图定位同一个门控） */
        boolean wanted();
        /** 工具自己的浮窗会被截进画面，这些区域边框判断时跳过 */
        float[][] masks();
        /** 小地图已经丢了多久（毫秒）；从没定位成功过 = 很大的数 */
        long minimapLostMs(long now);
        /** 正在校准吗（校准线程还没做完时别再发起） */
        boolean calibrating();
        /** 发起一次后台校准；做完后 Host 要调 watch.onResult */
        void startCalibration(int tryNo, boolean fallback);
    }

    private final Host host;
    private final BigMapWatch watch;
    private String lastText = "";

    public BigMapTask(Host host, BigMapWatch watch, Cadence cadence) {
        super(cadence);
        this.host = host; this.watch = watch;
    }

    public BigMapWatch watch() { return watch; }

    @Override public String id() { return "bigmap"; }

    @Override public String title() { return "大地图识别"; }

    @Override public Roi roi() { return Roi.FULL; }

    @Override public int sampleWidth() { return SceneGrid.SAMPLE_W; }

    @Override public boolean gate(Frame small) { return host.wanted(); }

    @Override public Outcome run(Frame small, long now) {
        BigMapDetector.Reading r = BigMapDetector.read(small, host.masks());
        BigMapWatch.Act a = watch.onScene(r.yes, now);
        // 不再在小地图丢失时自动试大地图全图对齐（那是很重的多尺度匹配，草地/河边会隔几十秒就跑一次，发热还拖慢小地图）；
        // 只有真的看到大地图边框才自动校准，手动「大地图校准」按钮照常可用。
        if (a == BigMapWatch.Act.ALIGN) host.startCalibration(1, false);
        String t = r + " · " + watch.state();
        boolean changed = !t.equals(lastText);
        lastText = t;
        return r.yes ? Outcome.found("大地图：" + t, changed) : Outcome.none("大地图：" + t);
    }
}
