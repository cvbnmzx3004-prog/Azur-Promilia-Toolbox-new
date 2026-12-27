package com.azp.defog.vision;

import java.util.ArrayList;
import java.util.List;

/**
 * 识别任务的调度中心。
 *
 * 取帧（尤其是 Shizuku 的 screencap）是最贵的一步，所以多个任务共用一次取帧：
 *   due(now)        → 哪些任务到期了
 *   rois(due)       → 它们要看的区域（取帧层只取外接矩形，不取整屏）
 *   dispatch(frame) → 把帧裁给每个任务，预检、识别、计时、更新各自的节奏
 * 任务各有各的节奏：体力 10 秒一次、将来的地图定位 1 秒一次，到点才跑，不会互相拖着。
 *
 * 线程：取帧线程调用 due / dispatch；界面线程只读 stats()。纯 Java，没有 android 依赖。
 */
public final class VisionHub {

    /** 日志出口，由 Android 层接到取帧记录；自检时可以直接打印 */
    public interface Log {
        void info(String tag, String text);
        void fail(String tag, String text);
    }

    /**
     * 每次取帧、所有到期任务都跑完之后调用一次（在更新各任务的下次到期时间之前）。
     * 几个任务要根据彼此的结果一起决定节奏时用它（体力：认出「委托界面」→ 体力识别提高频率）。
     * 在取帧线程上调用；抛出的异常会被接住。
     */
    public interface Listener {
        void onRuns(List<Run> runs, long now);
    }

    /** 一个任务这一次的执行结果 */
    public static final class Run {
        public final VisionTask task;
        public final Outcome outcome;
        public final long costMs;
        public Run(VisionTask task, Outcome outcome, long costMs) {
            this.task = task; this.outcome = outcome; this.costMs = costMs;
        }
    }

    private static final class Entry {
        final VisionTask task;
        final Meter meter = new Meter();
        long nextDue;
        long lastRun;
        Entry(VisionTask t) { task = t; }
    }

    private final List<Entry> entries = new ArrayList<Entry>();
    private volatile Listener listener;

    public void setListener(Listener l) {
        listener = l;
    }

    public synchronized void register(VisionTask t) {
        entries.add(new Entry(t));
    }

    public synchronized int size() {
        return entries.size();
    }

    /** 回到游戏 / 重新开始监测：所有任务立刻到期，节奏从快档开始（耗时统计保留） */
    public synchronized void wake(long now) {
        for (Entry e : entries) {
            e.task.cadence().reset();
            e.nextDue = now;
            e.lastRun = 0;
        }
    }

    /** 只叫醒一个任务：地图页刚打开 / 回到游戏时用，不影响别的任务的节奏 */
    public synchronized void wakeOne(VisionTask t, long now) {
        Entry e = find(t);
        if (e == null) return;
        e.task.cadence().reset();
        e.nextDue = now;
    }

    /** 清零统计和节奏（重新启动服务时） */
    public synchronized void resetAll() {
        for (Entry e : entries) {
            e.task.cadence().reset();
            e.meter.reset();
            e.nextDue = 0;
            e.lastRun = 0;
        }
    }

    /** 到期的任务（可能为空） */
    public synchronized List<VisionTask> due(long now) {
        List<VisionTask> out = new ArrayList<VisionTask>();
        for (Entry e : entries) if (e.nextDue <= now) out.add(e.task);
        return out;
    }

    /** 离最近一次到期还有多久；没有任务返回 Long.MAX_VALUE */
    public synchronized long nextDelay(long now) {
        long best = Long.MAX_VALUE;
        for (Entry e : entries) best = Math.min(best, Math.max(0, e.nextDue - now));
        return best;
    }

    /** 到期任务里需要「原尺寸区域」的那些的区域（只要缩略图的任务不算，可能为空数组） */
    public static Roi[] rois(List<VisionTask> tasks) {
        List<Roi> l = new ArrayList<Roi>();
        for (VisionTask t : tasks) if (t.sampleWidth() <= 0) l.add(t.roi());
        return l.toArray(new Roi[0]);
    }

    /** 到期任务里要的缩略图宽度（取最大的）；没有任务要缩略图返回 0 */
    public static int sampleWidth(List<VisionTask> tasks) {
        int w = 0;
        for (VisionTask t : tasks) w = Math.max(w, t.sampleWidth());
        return w;
    }

    /**
     * 取到画面之后：逐个到期任务裁剪、预检、识别、计时，并据结果更新它自己的节奏。
     * 每个任务的异常单独接住，一个任务出错不影响别的任务，也不会让取帧线程挂掉。
     *
     * @param captureMs 这次取帧（含解码）的耗时，按到期任务数均摊计入各任务的耗时
     */
    public List<Run> dispatch(Frame frame, List<VisionTask> tasks, long captureMs, long now, Log log) {
        List<Run> runs = new ArrayList<Run>();
        long share = tasks.isEmpty() ? 0 : captureMs / tasks.size();
        for (VisionTask t : tasks) {
            long t0 = System.nanoTime();
            Outcome o;
            Frame sub = t.sampleWidth() > 0 ? frame.small : frame.crop(t.roi());
            if (sub == null) {
                o = Outcome.miss("取到的画面不含「" + t.title() + "」所需的区域");
            } else if (!t.gate(sub)) {
                o = Outcome.miss("预检没通过（当前画面不像「" + t.title() + "」的目标界面）");
            } else {
                try {
                    o = t.run(sub, now);
                } catch (Throwable ex) {
                    o = Outcome.miss("识别异常：" + ex);
                    if (log != null) log.fail(t.id(), "识别异常：" + ex);
                }
            }
            long cost = (System.nanoTime() - t0) / 1000000L + share;
            runs.add(new Run(t, o, cost));
        }
        // 先让监听者看一遍所有结果（它可能据此改节奏），再统一更新各任务的下次到期时间
        Listener l = listener;
        if (l != null) {
            try {
                l.onRuns(runs, now);
            } catch (Throwable ex) {
                if (log != null) log.fail("节奏", "节奏判断异常：" + ex);
            }
        }
        for (Run r : runs) update(r.task, r.outcome, r.costMs, now);
        return runs;
    }

    /** 取帧本身失败时，让相关任务也退避一下，不要每个周期都硬撞 */
    public synchronized void captureFailed(List<VisionTask> tasks, long now) {
        for (VisionTask t : tasks) {
            Entry e = find(t);
            if (e == null) continue;
            t.cadence().captureFailed();
            e.nextDue = now + t.cadence().delayMs(now);
        }
    }

    private synchronized void update(VisionTask t, Outcome o, long cost, long now) {
        Entry e = find(t);
        if (e == null) return;
        t.cadence().report(o.hit, o.changed, cost);
        long interval = e.lastRun == 0 ? 0 : now - e.lastRun;
        e.meter.add(cost, interval);
        e.lastRun = now;
        e.nextDue = now + t.cadence().delayMs(now);
    }

    private Entry find(VisionTask t) {
        for (Entry e : entries) if (e.task == t) return e;
        return null;
    }

    /** 一行一个任务：节奏、下次间隔、耗时统计。写进心跳记录，也给界面显示。 */
    public synchronized String stats() {
        StringBuilder sb = new StringBuilder();
        for (Entry e : entries) {
            if (sb.length() > 0) sb.append("；");
            long now = System.currentTimeMillis();
            sb.append(e.task.title()).append("：节奏 ").append(e.task.cadence().mode())
              .append("（").append(e.task.cadence().delayMs(now) / 1000.0).append(" 秒）· ")
              .append(e.meter.summary());
        }
        return sb.toString();
    }
}
