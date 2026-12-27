package com.azp.defog.maplive;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;

import com.azp.defog.mapnav.BaseMap;
import com.azp.defog.mapnav.BigMapAligner;
import com.azp.defog.mapnav.BigMapDetector;
import com.azp.defog.mapnav.BigMapSpectrum;
import com.azp.defog.mapnav.DayMarks;
import com.azp.defog.mapnav.BigMapTask;
import com.azp.defog.mapnav.BigMapWatch;
import com.azp.defog.mapnav.DayRoll;
import com.azp.defog.mapnav.Fix;
import com.azp.defog.mapnav.FogFiles;
import com.azp.defog.mapnav.FogMap;
import com.azp.defog.mapnav.FogTracker;
import com.azp.defog.mapnav.LocationStore;
import com.azp.defog.mapnav.MapTracker;
import com.azp.defog.mapnav.UMap;
import com.azp.defog.mapnav.MapCal;
import com.azp.defog.mapnav.MapLocateTask;
import com.azp.defog.mapnav.MapPack;
import com.azp.defog.mapnav.MiniMapGeometry;
import com.azp.defog.mapnav.Plane;
import com.azp.defog.overlay.FloatHud;
import com.azp.defog.stamina.ShellFrameSource;
import com.azp.defog.stamina.VisionRuntime;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.Roi;
import com.azp.defog.vision.VisionTask;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.TimeZone;

/**
 * 地图识别运行时（进程唯一）：持有当前地图的底图 / 定位器 / 位置 / 迷雾，以及「有没有人在看」的门控。
 * 地图包由 MapStore 从桌面工具 zip 导入；切地图、首次导入都会重建 Locator，任务本身不用重新注册。
 */
public final class MapRuntime implements MapLocateTask.Source, MapLocateTask.Gate, BigMapTask.Host {

    private static final long SAVE_EVERY_MS = 30000;
    private static MapRuntime inst;
    private static boolean colorsChecked;

    public static synchronized MapRuntime get(Context c) {
        if (inst == null) inst = new MapRuntime(c.getApplicationContext());
        return inst;
    }

    private final Context app;
    private final Object lock = new Object();
    private final SharedPreferences sp;

    private List<MapStore.Item> items = new ArrayList<>();
    private String currentId = "";
    private MapPack.Meta meta;
    private Plane plane;
    private int[] displayPx;
    private int displayW, displayH;
    private BaseMap base;
    private MapCal cal;
    private MapTracker locator;
    private LocationStore store = new LocationStore();
    private FogTracker fogTracker;
    private FogMap fog;
    private File fogDir;
    private long lastSaveAt;
    private long lastAutoSwitchAt;
    private int hintMiss;
    private boolean hintOn;
    private double speedUnits;                 // 最近真实跟踪测到的移动速度（世界单位/秒）
    private double lastHeading = Double.NaN;   // 箭头方向（屏幕坐标弧度，y 向下）
    private long lastRealT;                    // 上一次真实 TRACKING 的墙钟时间
    private double lastRealWX, lastRealWY;
    private long lastDrT;                      // 上一次推算的时间
    private float[] lastThumb;                 // 小地图环形亮度缩略，用来判断是否在移动
    private volatile boolean calibrating;
    private boolean fogDirty;
    private volatile int version;

    private volatile boolean viewing, syncOn, gameFg;
    private volatile VisionTask task;
    private volatile VisionTask bigTask;
    private final BigMapWatch bigWatch = new BigMapWatch();
    private volatile String calBrief = "";
    private volatile long calBriefUntil;
    private final HashMap<String, BigMapSpectrum> spectra = new HashMap<>();
    private final HashMap<String, Double> bigScale = new HashMap<>();   // 每张地图上一次校准成功的缩放（下次先试它）
    private volatile String bigNote = "";

    // 迷雾层的用户设置（azp_map）：fog_on 开关；fog_roll 换日时怎么办（DayRoll）
    private volatile boolean fogOn = true;
    private int rollPolicy = DayRoll.AUTO;
    private volatile boolean rollPending;
    private long pendingDay = Long.MIN_VALUE;
    /** 全屏地图开着。除了小地图那个透明圆孔，取到的画面都是我们自己的地图：不能拿去认大地图 */
    private volatile boolean covered;

    private MapRuntime(Context c) {
        app = c;
        sp = c.getSharedPreferences("azp_map", Context.MODE_PRIVATE);
        fogDir = new File(c.getFilesDir(), "fog");
        fogOn = sp.getBoolean("fog_on", true);
        rollPolicy = DayRoll.sanitize(sp.getInt("fog_roll", DayRoll.AUTO));
        loadIndex();
        ensureColorsAsync();
    }

    /** 1.3.0020 起的彩色底图（<id>.png）缺失时：后台从收件目录的 zip 重新导入一次补齐（升级后不用手动重导） */
    private void ensureColorsAsync() {
        if (colorsChecked) return;
        boolean need = false;
        for (MapStore.Item it : items) {
            if (!new File(it.plane.getParentFile(), it.meta.id + ".png").isFile()) { need = true; break; }
        }
        if (!need) { colorsChecked = true; return; }
        colorsChecked = true;
        new Thread(new Runnable() {
            @Override public void run() {
                final java.util.List<String> log = new java.util.ArrayList<>();
                int n = 0;
                try { n = MapStore.importInbox(app, log); } catch (Throwable t) { log.add(String.valueOf(t)); }
                com.azp.defog.RunLog.i("地图", "自动补彩色底图：导入 " + n + " 张（收件目录 " + MapStore.inbox().getAbsolutePath() + "）" + (log.isEmpty() ? "" : " ｜ " + log.get(0)));
                if (n > 0) reload();
            }
        }).start();
    }

    // ------------------------------------------------------------ 索引 / 切图

    private void loadIndex() {
        synchronized (lock) {
            items = MapStore.list(app);
            Collections.sort(items, new Comparator<MapStore.Item>() {
                @Override public int compare(MapStore.Item a, MapStore.Item b) {
                    return rank(a.meta.id) - rank(b.meta.id);
                }
            });
            String want = sp.getString("current", "");
            if (!hasId(want)) want = items.isEmpty() ? "" : items.get(0).meta.id;
            if (!want.isEmpty()) loadLocked(want); else clearLocked();
        }
    }

    private static int rank(String id) {
        if ("xinaya".equals(id)) return 0;
        if ("fulisi".equals(id)) return 1;
        if ("shalulu".equals(id)) return 2;
        return 9;
    }

    private boolean hasId(String id) {
        for (MapStore.Item it : items) if (it.meta.id.equals(id)) return true;
        return false;
    }

    private void loadLocked(String id) {
        MapStore.Item it = null;
        for (MapStore.Item x : items) if (x.meta.id.equals(id)) { it = x; break; }
        if (it == null) { clearLocked(); return; }
        try {
            Plane p = MapStore.loadPlane(it);
            MapPack.Meta m = it.meta;
            BaseMap b = new BaseMap(m.id, p, m.mmScale, -MapCal.WORLD_HALF, -MapCal.WORLD_HALF, m.unitsPerPx());
            MapCal c = m.cal();
            long day = dayKey(System.currentTimeMillis());
            FogMap fm = FogFiles.loadOrNew(fogDir, c, 4.0, day, rollPolicy == DayRoll.AUTO);
            plane = p; meta = m; base = b; cal = c; locator = new MapTracker(b, buildUMap(p, m.mmScale), MiniMapGeometry.DEFAULT);
            store = new LocationStore();
            speedUnits = 0; lastHeading = Double.NaN; lastRealT = 0; lastDrT = 0; lastThumb = null;
            fog = fm; fogTracker = new FogTracker(c, fm);
            displayPx = null; displayW = displayH = 0;
            File disp = new File(it.plane.getParentFile(), m.id + ".png");
            if (disp.isFile()) {
                Bitmap bmp = BitmapFactory.decodeFile(disp.getAbsolutePath());
                if (bmp != null) {
                    displayW = bmp.getWidth(); displayH = bmp.getHeight();
                    displayPx = new int[displayW * displayH];
                    bmp.getPixels(displayPx, 0, displayW, 0, 0, displayW, displayH);
                    bmp.recycle();
                }
            }
            currentId = m.id;
            rollPending = false; pendingDay = Long.MIN_VALUE;
            fogDirty = false;
            lastSaveAt = System.currentTimeMillis();
            version++;
            sp.edit().putString("current", m.id).apply();
        } catch (Throwable t) {
            clearLocked();
        }
    }

    /** 定位用的 1u 尺度 8 位底图（几 MB），换地图时重建 */
    private static UMap buildUMap(Plane p, double pxPerU) {
        byte[] b = new byte[p.w * p.h];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Math.round(p.v[i]);
        return UMap.build(b, p.w, pxPerU);
    }

    private void clearLocked() {
        plane = null; meta = null; base = null; cal = null; locator = null; fog = null; fogTracker = null;
        displayPx = null; displayW = displayH = 0; hintOn = false; hintMiss = 0;
        currentId = "";
        version++;
    }

    /** 导入完成后重新读索引（尽量保留当前地图） */
    public void reload() {
        synchronized (spectra) { spectra.clear(); }
        synchronized (lock) {
            items = MapStore.list(app);
            Collections.sort(items, new Comparator<MapStore.Item>() {
                @Override public int compare(MapStore.Item a, MapStore.Item b) {
                    return rank(a.meta.id) - rank(b.meta.id);
                }
            });
            if (!currentId.isEmpty() && hasId(currentId)) loadLocked(currentId);
            else if (!items.isEmpty()) loadLocked(items.get(0).meta.id);
            else clearLocked();
        }
    }

    public boolean switchMap(String id) {
        synchronized (lock) {
            if (!hasId(id)) return false;
            if (id.equals(currentId)) return true;
            saveLockedNow();
            loadLocked(id);
        }
        wakeIfActive();
        return true;
    }

    /** 删除全部已导入地图（同时清掉它们的迷雾存档） */
    public void deleteAll() {
        synchronized (spectra) { spectra.clear(); }
        synchronized (lock) {
            MapStore.deleteAll(app);
            items = new ArrayList<>();
            clearLocked();
        }
        rmrf(fogDir);
    }

    public List<MapPack.Meta> metas() {
        List<MapPack.Meta> out = new ArrayList<>();
        synchronized (lock) { for (MapStore.Item it : items) out.add(it.meta); }
        return out;
    }

    // ------------------------------------------------------------ 门控 / 唤醒

    @Override public boolean active() {
        return locator != null && (viewing || syncOn || covered) && gameFg;
    }

    /** 全屏地图开着：小地图定位照常（窗口在小地图那里留了透明圆孔，见 FullMapWindow），大地图校准暂停 */
    public void setCovered(boolean b) {
        if (covered == b) return;
        covered = b;
        version++;
        wakeIfActive();
    }

    public boolean covered() { return covered; }

    @Override public MapTracker locator() { return locator; }

    @Override public LocationStore store() { return store; }

    public void setViewing(boolean b) {
        if (viewing == b) return;
        viewing = b;
        wakeIfActive();
    }

    public boolean syncOn() { return syncOn; }

    public void setSync(boolean b) {
        if (syncOn == b) return;
        syncOn = b;
        sp.edit().putBoolean("sync", b).apply();
        wakeIfActive();
    }

    public void restoreSync() { syncOn = sp.getBoolean("sync", false); }

    public void setGameForeground(boolean b) {
        if (gameFg == b) return;
        gameFg = b;
        if (b) wakeIfActive();
    }

    public void setTask(VisionTask t) { task = t; }

    public void setBigTask(VisionTask t) { bigTask = t; }

    private void wakeIfActive() {
        VisionTask t = task, b = bigTask;
        if (t == null || !active()) return;
        try {
            long now = System.currentTimeMillis();
            VisionRuntime.hub(app).wakeOne(t, now);
            if (b != null) VisionRuntime.hub(app).wakeOne(b, now);
        } catch (Throwable ignored) { }
    }

    /** 正在快速移动（骑乘冲刺 / 飞行，≥ 6.5 米/秒）：每一帧走得远，取帧要更密 */
    public boolean fast() {
        MapCal c = cal;
        return c != null && speedUnits > c.metersToUnits(6.5);
    }

    /** 浮窗里联网星图比默认多放大几级（-3 ~ 3） */
    public int miniZoom() { return sp.getInt("mini_zoom", 0); }

    public void setMiniZoom(int z) { sp.edit().putInt("mini_zoom", z).apply(); }

    /** 给节奏类用：到点就读一次手机状态（发热 / 省电 / 电量） */
    public void perfRefresh(long now) { PerfSampler.refresh(app, now); }

    public BigMapWatch bigWatch() { return bigWatch; }

    public BigMapWatch.State bigWatchState() { return bigWatch.state(); }

    /** 大地图自动校准的最近一句话（给浮窗地图页 / 设置页显示） */
    public String bigNote() { return bigNote; }

    // ------------------------------------------------------------ 定位结果 → 迷雾

    @Override public void afterFix(Fix fx, long now) {
        synchronized (lock) {
            if (fogTracker == null) return;
            rollCheckLocked(System.currentTimeMillis());
            boolean dr = fx.note != null && fx.note.startsWith("推算");
            // 真实跟踪结果才更新速度；推算结果不算
            if (fx.state == Fix.State.TRACKING && !dr) {
                long dtMs = fx.time - lastRealT;
                if (lastRealT > 0 && dtMs > 150 && dtMs < 6000) {
                    double dt = dtMs / 1000.0;
                    double dist = Math.hypot(fx.worldX - lastRealWX, fx.worldY - lastRealWY);
                    double sp = dist / dt;
                    double maxSp = cal != null ? cal.metersToUnits(60) : 400;
                    if (sp > maxSp) sp = 0;               // 传送 / 校准跳变不算
                    if (sp > 0.8) speedUnits = 0.6 * speedUnits + 0.4 * sp;   // 只记「在动」的速度，站住时保留上次值
                }
                lastRealT = fx.time; lastRealWX = fx.worldX; lastRealWY = fx.worldY;
                lastDrT = fx.time;
            }
            if (fogOn) {
                try { fogTracker.onFix(fx, SystemClock.elapsedRealtime()); } catch (Throwable ignored) { }
            }
            fogDirty = true;
            version++;
            maybeSaveLocked(System.currentTimeMillis());
        }
    }

    // ------------------------------------------------------------ 无地标时的航位推算 / 大地图校准

    @Override public boolean calibrating() { return calibrating; }

    /** 最近一次校准的结果短句，显示 8 秒；没有就是空 */
    public String calBrief() { return System.currentTimeMillis() < calBriefUntil ? calBrief : ""; }

    private void toast(final String s) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                try { android.widget.Toast.makeText(app, s, android.widget.Toast.LENGTH_LONG).show(); } catch (Throwable ignored) { }
            }
        });
    }

    // ---- BigMapTask.Host ----

    /** 全屏地图盖着时屏幕上是我们自己的画面，不看大地图 */
    @Override public boolean wanted() { return active() && !covered; }

    @Override public float[][] masks() {
        try { return FloatHud.maskRects(); } catch (Throwable t) { return null; }
    }

    @Override public long minimapLostMs(long now) {
        long t = lastRealT;
        return t == 0 ? Long.MAX_VALUE / 4 : Math.max(0, now - t);
    }

    @Override public void startCalibration(int tryNo, boolean fallback) { runCalibration(false, tryNo, fallback); }

    /**
     * 手动「大地图校准」（浮窗地图页右上的按钮）：不看边框线索，直接截一整屏做一次。
     * 自动校准走同一条路（见 BigMapTask / BigMapWatch），区别只是触发时机和「第 2 次起会去别的地图上找」。
     */
    public void calibrateBigMapAsync() {
        if (covered) { toast("先点「返回」关掉全屏地图，再校准"); return; }
        runCalibration(true, 0, false);
    }

    /** brief = 给用户看的短句（浮窗地图页 / 弹提示）；自动校准只在成功时提示，免得打扰 */
    private void reportBig(boolean manual, BigMapWatch.Verdict v, String note, String brief) {
        bigNote = note;
        boolean ok = v == BigMapWatch.Verdict.ACCEPT || v == BigMapWatch.Verdict.ACCEPT_LOW;
        if (brief.length() > 0 && (manual || ok)) {
            calBrief = brief; calBriefUntil = System.currentTimeMillis() + 8000;
            version++;
            if (manual) toast("大地图校准：" + brief);
        }
        com.azp.defog.RunLog.i("地图", "大地图校准：" + note);
        if (!manual) bigWatch.onResult(v, System.currentTimeMillis());
    }

    /** 某张已导入地图的校准频谱（约 2 MB，算一次留着；重新导入 / 删除地图后清空）。只在校准线程上调 */
    private BigMapSpectrum spectrumOf(MapStore.Item it) {
        synchronized (spectra) {
            BigMapSpectrum s = spectra.get(it.meta.id);
            if (s != null) return s;
            try {
                s = BigMapSpectrum.of(it.meta.id, MapStore.loadPlane8(it), it.meta.side);
                spectra.put(it.meta.id, s);
                return s;
            } catch (Throwable t) {
                com.azp.defog.RunLog.i("地图", "校准用底图读取失败 " + it.meta.id + "：" + t);
                return null;
            }
        }
    }

    /**
     * 先在当前地图、再在其他地图上试常用缩放（快）；都不中才扫全部缩放（慢，其他地图只在手动 / 第 2 次起扫）。
     * @param cands 第一张是当前地图
     */
    private BigMapAligner.Result alignAny(BigMapAligner.Screen sc, List<MapStore.Item> cands, double px, double py,
                                          boolean deepOthers, MapStore.Item[] usedOut) {
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < cands.size(); i++) {
                if (pass == 1 && i > 0 && !deepOthers) break;
                MapStore.Item it = cands.get(i);
                BigMapSpectrum sp = spectrumOf(it);
                if (sp == null) continue;
                Double hs;
                synchronized (lock) { hs = bigScale.get(it.meta.id); }
                BigMapAligner.Result r = sc.align(sp, i == 0 ? px : Double.NaN, i == 0 ? py : Double.NaN,
                        hs == null ? 0 : hs, pass == 1);
                if (r != null) { usedOut[0] = it; return r; }
            }
        }
        return null;
    }

    private void runCalibration(final boolean manual, final int tryNo, final boolean fallback) {
        final double priorX, priorY;
        final long priorT;
        final BaseMap bm;
        final double maxPxPerS;
        final List<MapStore.Item> cands = new ArrayList<>();
        synchronized (lock) {
            if (calibrating) {
                if (!manual) reportBig(false, BigMapWatch.Verdict.FAIL, "上一次校准还没做完，稍后再试", "");
                return;
            }
            if (locator == null || base == null) {
                reportBig(manual, BigMapWatch.Verdict.FAIL, "还没有导入地图包", "还没有导入地图包");
                return;
            }
            Fix g = store.lastGood();
            if (g != null && g.hasPosition()) { priorX = g.x; priorY = g.y; priorT = g.time; }
            else { priorX = Double.NaN; priorY = Double.NaN; priorT = 0; }
            bm = base;
            maxPxPerS = (cal != null ? cal.metersToUnits(40) : 400) / Math.max(0.01, bm.unitsPerPx);
            for (MapStore.Item it : items) if (it.meta.id.equals(bm.id)) cands.add(it);
            for (MapStore.Item it : items) if (!it.meta.id.equals(bm.id)) cands.add(it);
            calibrating = true;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                BigMapWatch.Verdict verdict = BigMapWatch.Verdict.FAIL;
                String note = "", brief = "";
                long t0 = SystemClock.elapsedRealtime();
                try {
                    ShellFrameSource.Grab gr = ShellFrameSource.grab(app, new Roi[]{Roi.of(0f, 0f, 1f, 1f)}, false);
                    Frame f = gr == null ? null : gr.frame;
                    if (f == null) {
                        note = "取屏失败 " + (gr == null ? "" : gr.error);
                        brief = "取屏失败";
                        return;
                    }
                    float[][] mk = masks();
                    if (!fallback) {
                        // 自动触发隔了一两秒才真正取到整屏，期间地图可能已经关了；手动点的时候也可能根本没打开：对着整屏看一眼边框
                        Frame sm = Frame.sampleWhole(f.px, f.w, f.h, Frame.stepFor(f.w, com.azp.defog.vision.SceneGrid.SAMPLE_W));
                        BigMapDetector.Reading rd = BigMapDetector.read(sm, mk);
                        if (!rd.yes && !manual) { note = "取屏时地图已经关了，不校准"; return; }
                        if (!rd.yes && rd.edges >= 3 && rd.mean < 0.05) {
                            note = "画面不是冒险地图（" + rd + "）"; brief = "没看到冒险地图，先在游戏里打开它再点";
                            return;
                        }
                    }
                    BigMapAligner.Screen sc = BigMapAligner.Screen.of(f, mk);
                    if (sc == null) { note = "画面太小或不是整屏 " + f.w + "×" + f.h; brief = "取到的画面不完整"; return; }
                    long ageMs = priorT > 0 ? System.currentTimeMillis() - priorT : -1;
                    boolean havePrior = !Double.isNaN(priorX) && ageMs >= 0 && ageMs <= 30000;
                    MapStore.Item[] usedOut = new MapStore.Item[1];
                    BigMapAligner.Result res = alignAny(sc, cands, havePrior ? priorX : Double.NaN, havePrior ? priorY : Double.NaN,
                            manual || tryNo >= 2, usedOut);
                    if (res == null) {
                        note = "没对上（" + (manual ? "手动" : "第 " + tryNo + " 次") + "，试了 " + cands.size() + " 张地图）" + (sc.arrow == null ? "" : " " + sc.arrow);
                        brief = "没对上：换个缩放再试一次";
                        return;
                    }
                    MapPack.Meta um = usedOut[0].meta;
                    boolean same = um.id.equals(bm.id);
                    if (res.arrow != null && res.arrow.edge) {
                        note = "地图对上了（" + titleOf(um.id) + " " + res + "），但角色不在画面里，不采用";
                        brief = "角色不在画面里：把地图拖回角色附近";
                        return;
                    }
                    if (!same && !res.fromArrow()) {
                        // 传送前翻看别的地图也是这个样子，没有箭头就不能认定人在那张图上
                        verdict = BigMapWatch.Verdict.REJECT_FAR;
                        note = "画面是 " + titleOf(um.id) + "，但没看到角色箭头，不切换（" + res + "）";
                        brief = "这是" + titleOf(um.id) + "，但没看到你的角色";
                        return;
                    }
                    double dist = same && havePrior ? Math.hypot(res.baseX - priorX, res.baseY - priorY) : Double.NaN;
                    if (res.fromArrow()) verdict = BigMapWatch.Verdict.ACCEPT;      // 直接读到了角色的位置：拖动过地图、刚传送都不影响
                    else {
                        verdict = BigMapWatch.judge(true, dist, ageMs, res.scale, f.srcW, maxPxPerS);
                        if (verdict == BigMapWatch.Verdict.REJECT_FAR && manual) verdict = BigMapWatch.Verdict.ACCEPT_LOW;   // 用户手点的：相信用户
                    }
                    if (verdict == BigMapWatch.Verdict.REJECT_FAR) {
                        note = String.format("对上了（%s），但和上次位置相差 %.0f 底图像素，可能拖动过地图，不采用", res, dist);
                        brief = "可能拖动过地图，没有采用";
                        return;
                    }
                    double wx = -MapCal.WORLD_HALF + res.baseX * um.unitsPerPx(), wy = -MapCal.WORLD_HALF + res.baseY * um.unitsPerPx();
                    long now = System.currentTimeMillis();
                    double conf = (verdict == BigMapWatch.Verdict.ACCEPT ? 0.9 : 0.6) * (res.strong ? 1.0 : 0.85);
                    Fix fx = Fix.predicted(res.baseX, res.baseY, wx, wy, conf, now, "大地图校准");
                    if (!same) switchMap(um.id);
                    synchronized (lock) {
                        if (locator == null || (same ? base != bm : !um.id.equals(currentId))) {
                            verdict = BigMapWatch.Verdict.FAIL; note = "校准时切了地图，丢弃"; brief = "刚切了地图，再点一次"; return;
                        }
                        locator.seed(res.baseX, res.baseY, now);
                        bigScale.put(um.id, res.scale);
                        store.publish(fx);
                        afterFix(fx, now);
                    }
                    note = "成功 " + res + String.format(" → 世界(%.0f,%.0f)", wx, wy)
                            + (same ? "" : "，已切到 " + titleOf(um.id))
                            + (verdict == BigMapWatch.Verdict.ACCEPT_LOW ? "（没看到角色箭头，按镜头中心算，可信度较低）" : "");
                    brief = (same ? "校准成功" : "校准成功，已切到" + titleOf(um.id)) + (verdict == BigMapWatch.Verdict.ACCEPT_LOW ? "（按画面中心）" : "");
                } catch (Throwable t) {
                    note = "失败：" + t;
                    brief = "校准出错，详见运行日志";
                } finally {
                    calibrating = false;
                    note += " · 用时 " + (SystemClock.elapsedRealtime() - t0) + " ms";
                    reportBig(manual, verdict, note, brief);
                }
            }
        }, "azp-bigmap").start();
    }

    /** 换日（04:00）：按用户选的方式处理（自动换新 / 保留 / 问我）。调用方持有 lock */
    private void rollCheckLocked(long nowMs) {
        if (fog == null) return;
        long dk = dayKey(nowMs);
        if (rollPending && dk == fog.dayKey()) { rollPending = false; pendingDay = Long.MIN_VALUE; }
        switch (DayRoll.decide(rollPolicy, fog.dayKey(), dk, pendingDay)) {
            case CLEAR:
                if (fogTracker != null) fogTracker.breakSegment();
                fog.rollover(dk);
                fogDirty = true; version++;
                break;
            case ADOPT:
                fog.adoptDay(dk);
                fogDirty = true; version++;
                break;
            case PENDING:
                pendingDay = dk; rollPending = true; version++;
                break;
            default:
                break;
        }
    }

    /** 每秒由浮窗地图页 / 全屏同步页调：换日（04:00）与定时落盘 */
    public void tick(long nowMs) {
        synchronized (lock) {
            if (fog == null) return;
            rollCheckLocked(nowMs);
            maybeSaveLocked(nowMs);
        }
    }

    private void maybeSaveLocked(long now) {
        if (!fogDirty || now - lastSaveAt < SAVE_EVERY_MS) return;
        saveLockedNow();
    }

    private void saveLockedNow() {
        if (fog == null || !fogDirty) return;
        try {
            FogFiles.save(fogDir, fog);
            fogDirty = false;
            lastSaveAt = System.currentTimeMillis();
        } catch (Throwable ignored) { }
    }

    public void flush() { synchronized (lock) { saveLockedNow(); } }

    static long dayKey(long nowMs) {
        int tzMin = TimeZone.getDefault().getOffset(nowMs) / 60000;
        return FogMap.dayKey(nowMs, tzMin, 4);
    }

    // ------------------------------------------------------------ 迷雾层：开关 / 换日 / 重置（用户决定）

    public boolean fogOn() { return fogOn; }

    /** 关闭 = 暂停记录并隐藏；已经擦出来的迷雾保留在存档里，再打开接着用 */
    public void setFogOn(boolean b) {
        synchronized (lock) {
            if (fogOn == b) return;
            fogOn = b;
            sp.edit().putBoolean("fog_on", b).apply();
            if (!b && fogTracker != null) fogTracker.breakSegment();
            fogDirty = true;
            version++;
        }
    }

    public int rollPolicy() { return rollPolicy; }

    /** 换日时怎么办（DayRoll.AUTO / KEEP / ASK）。正在等用户选的时候改成 AUTO / KEEP 会立刻照新的选择处理 */
    public void setRollPolicy(int p) {
        synchronized (lock) {
            p = DayRoll.sanitize(p);
            rollPolicy = p;
            sp.edit().putInt("fog_roll", p).apply();
            if (p != DayRoll.ASK) { rollPending = false; pendingDay = Long.MIN_VALUE; }
            rollCheckLocked(System.currentTimeMillis());
            version++;
        }
    }

    /** 新的一天了，迷雾先保留着，等用户选「换新」还是「保留」（只有「问我」会出现） */
    public boolean rollPending() { return rollPending; }

    /** 回答「新的一天」：fresh = 换新迷雾，否则保留现在的迷雾 */
    public void resolveRoll(boolean fresh) {
        if (fresh) { resetFog(); return; }
        synchronized (lock) {
            if (fog != null) { fog.adoptDay(dayKey(System.currentTimeMillis())); fogDirty = true; }
            rollPending = false; pendingDay = Long.MIN_VALUE;
            version++;
        }
    }

    /** 手动换新：清空当前地图的迷雾（两层），从现在开始重新记。不影响别的地图的迷雾存档 */
    public void resetFog() {
        synchronized (lock) {
            if (fog == null) return;
            if (fogTracker != null) fogTracker.breakSegment();
            fog.clear();
            fog.adoptDay(dayKey(System.currentTimeMillis()));
            rollPending = false; pendingDay = Long.MIN_VALUE;
            fogDirty = true;
            version++;
            saveLockedNow();
        }
    }

    /** 画图用的迷雾：关了就是 null（不画） */
    public FogMap fogForDraw() { return fogOn ? fog : null; }

    /** 一句话：迷雾现在怎么样（给地图页 / 设置页） */
    public String fogText() {
        FogMap f = fog;
        if (f == null) return "";
        if (!fogOn) return "迷雾层已关闭（暂停记录，已记的保留）";
        if (rollPending) return "新的一天：迷雾先保留着，等你选换新还是保留";
        double km2 = f.erasedAreaM2(FogMap.Layer.SEEN) / 1e6;
        return String.format("迷雾：已探索约 %.2f 平方公里 · 换日：%s", km2, DayRoll.NAMES[rollPolicy]);
    }

    // ------------------------------------------------------------ 手动标记（当天特殊奇波）

    private volatile DayMarks marks = DayMarks.empty(0);
    private String marksMap = "";

    /** 当前地图今天的标记；换图 / 过了 04:00 自动换成对应那份 */
    public DayMarks marks() {
        long day = dayKey(System.currentTimeMillis());
        synchronized (lock) {
            if (marks.day != day || !marksMap.equals(currentId)) {
                marksMap = currentId;
                marks = DayMarks.parse(sp.getString("marks_" + currentId, ""), day);
            }
            return marks;
        }
    }

    /** r（世界单位）内有标记就去掉，否则加一个。返回加了还是去掉了：1 / -1；满了 0 */
    public int toggleMark(double wx, double wy, double r) {
        synchronized (lock) {
            DayMarks a = marks(), b = a.toggle(wx, wy, r);
            if (a == b) return 0;
            marks = b;
            sp.edit().putString("marks_" + currentId, b.serialize()).apply();
            version++;
            return b.size() > a.size() ? 1 : -1;
        }
    }

    // ------------------------------------------------------------ 给界面读

    public int version() { return version; }
    public boolean hasMap() { return locator != null; }
    public String currentId() { return currentId; }
    public MapPack.Meta meta() { return meta; }
    public Plane plane() { return plane; }
    public int[] displayPixels() { return displayPx; }
    public int displayW() { return displayW; }
    public int displayH() { return displayH; }
    public BaseMap base() { return base; }
    public MapCal cal() { return cal; }
    public FogMap fog() { return fog; }

    public Fix fix() {
        Fix g = store.lastGood();
        return g != null ? g : store.snapshot();
    }

    /** 一句话状态（给浮窗地图页 / 全屏同步页 / 设置页） */
    public String statusText() {
        if (locator == null) return "还没有导入地图包";
        Fix f = fix();
        if (!CaptureOn()) return "屏幕识别没开，不取帧";
        if (f == null) return "等待定位";
        switch (f.state) {
            case TRACKING:
                if (f.note != null && f.note.startsWith("推算")) return String.format("推算中 · 仍可信 %.0f%%", f.conf * 100);
                if ("大地图校准".equals(f.note)) return "大地图校准 · 重新跟踪中";
                return String.format("跟踪中 · 可信 %.0f%%", f.conf * 100);
            case SEARCHING: return "搜索中…";
            default: return "定位丢失";
        }
    }

    private boolean CaptureOn() {
        try { return com.azp.defog.stamina.CaptureService.running(app); } catch (Throwable t) { return false; }
    }

    /** 当前地图的显示名 */
    public String mapTitle() { return titleOf(currentId); }

    private static String titleOf(String id) {
        if ("xinaya".equals(id)) return "新芽山谷";
        if ("fulisi".equals(id)) return "弗利斯";
        if ("shalulu".equals(id)) return "夏露露村";
        return id;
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
