package com.azp.defog.stamina;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import com.azp.defog.App;
import com.azp.defog.R;
import com.azp.defog.RunLog;
import com.azp.defog.Shell;
import com.azp.defog.maplive.MapRuntime;
import com.azp.defog.overlay.ClosePrompt;
import com.azp.defog.overlay.FloatHud;
import com.azp.defog.overlay.HudService;
import com.azp.defog.vision.Frame;
import com.azp.defog.vision.Outcome;
import com.azp.defog.vision.SceneTask;
import com.azp.defog.vision.VisionHub;
import com.azp.defog.vision.VisionTask;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.List;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 取帧服务。两条路线：
 *   sc  Shizuku / root 的 screencap（默认首选：没有授权弹窗，画面就是屏幕当前方向的真实内容）
 *   mp  MediaProjection 系统投屏（备选：没有 Shizuku 时用，每次启动要确认一次授权）
 *
 * 只在「游戏在前台」时取帧。前台判断见 GameWatch；工具自己在前台用 App.uiVisible()。
 * 抓到的右上角条带存到 files/frames/，同时留一份到 /sdcard/反虚化备份/帧/。
 *
 * 1.3H 起：轮询和取帧都在后台线程；所有失败、状态变化都写进取帧记录，不再静默返回。
 * 1.3.0012 起：取到画面之后交给识别框架（VisionHub）。多久取一次、取哪一块、认什么，由各识别任务自己声明
 * （见 vision 包与 docs/识别框架设计.md），本服务只管「游戏在不在前台、取帧、记录、通知」。
 */
public class CaptureService extends Service {

    public static final String ACTION_START_MP = "start_mp";
    public static final String ACTION_START_SC = "start_sc";
    public static final String ACTION_STOP = "stop";
    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";

    public static final String PREF = "stamina_capture";
    /** 最近一次启动用的路线（服务写；界面只读，别当成「用户的选择」） */
    public static final String KEY_ROUTE = "route";
    /** 用户的选择：auto / sc / mp。没选过 = auto（有 Shizuku 或 root 用 sc，否则 mp） */
    public static final String KEY_ROUTE_USER = "route_user";
    public static final String KEY_LAST = "last_strip";
    public static final String KEY_RUNNING = "running";
    public static final String KEY_PUBLIC = "last_public";
    public static final String KEY_FULL = "last_full";
    /** 最近一次条带识别结果（"142/300 · 原初之流" 或失败原因），界面直接显示 */
    public static final String KEY_OCR = "last_ocr";
    public static final String KEY_OCR_AT = "last_ocr_at";
    /** 其它识别任务的最近结果：KEY_TASK_PREFIX + 任务 id（体力同时写 KEY_OCR，界面沿用） */
    public static final String KEY_TASK_PREFIX = "last_task_";

    public static final String EXTRA_AUTO_MP = "auto_mp";
    public static final String EXTRA_SET_ROUTE = "set_route";

    private static final int NOTI_ID = 4211;
    private static final String CH = "stamina";
    private static final String CH_ALERT = "stamina_alert";

    private static final long POLL_MS = 2000;
    private static final long UNKNOWN_FG_INTERVAL_MS = 6000;  // 前台判断不出来时放慢取帧，不漏也不狂截
    private static final long SC_RETRY_MS = 3000;             // Shizuku 不可用时，每 3 秒记一次失败（别刷屏，也别沉默）
    private static final long THUMB_EVERY_MS = 5 * 60 * 1000L;
    /** 条带存盘：只在「没认出 / 读数变了 / 可疑」时存，稳定读数最多每分钟存一张（1.3.0011 是每帧都存） */
    private static final long STRIP_SAVE_MS = 60 * 1000L;
    /**
     * Shizuku 路线的前台判断要执行 dumpsys window（系统整份窗口状态），比取一帧还不便宜，所以不再每 2 秒问一次：
     *   · 已经在游戏里：只在要取帧之前确认一次（离开游戏最多晚一个识别周期才发现，不会多取帧）；
     *   · 不在游戏里：每 5 秒看一眼，进游戏后至多晚 5 秒开始识别。
     * 投屏路线保持每 2 秒一次（它的帧是系统一直在推，需要新鲜的前台状态）。
     */
    private static final long FG_IDLE_MS = 5000;
    private static final long FG_FRESH_MS = 2000;
    /** 浮窗正显示在屏幕上时，前台至少这么久确认一次：离开游戏后浮窗最多多留这么久（取帧节奏慢时前台判断也会跟着慢） */
    private static final long HUD_FG_MS = 4000;
    private static final int SC_FAIL_NOTIFY = 3;

    private enum State { OFF, SELF, GAME, OTHER, UNKNOWN }

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private Handler bg;

    private volatile boolean running = false;
    private volatile boolean destroyed = false;
    private static volatile boolean alive = false;
    private volatile String route = "sc";
    private int w, h, dpi;
    private volatile State state = State.UNKNOWN;

    // 以下字段只在后台线程读写（轮询与图像回调在同一个线程）
    private long lastShot = 0;
    private long lastBeat = 0;
    private long lastThumb = 0;
    private long lastDetect = 0;
    private long lastFgAt = 0;
    private long lastStripSave = 0;
    private VisionHub hub;
    private String lastSceneId = "";             // 最近一次记录过的界面 id，用来只记「界面变了」
    private long lastFailHint = 0;
    // 游戏关闭检测（判断逻辑在 CloseWatch，提醒在 ClosePrompt）
    private final CloseWatch closeWatch = new CloseWatch();
    private long lastProbeAt = 0;
    private String lastMapText = "";
    private long lastMapLogAt;
    private int lastProbeLogged = Integer.MIN_VALUE;
    private boolean promptUp = false;
    private long lastNotiAt = 0;
    private long lastFrameWall = 0;
    private long framesOk = 0;
    private long framesFail = 0;
    private int failStreak = 0;
    private boolean thumbWanted = true;
    private String lastNotiText = "";
    private String lastFgLogged = "\u0000";
    private final int[] skips = new int[State.values().length];

    // ------------------------------------------------------------ 对外入口

    public static void startMp(Context c, int code, Intent data) {
        Intent i = new Intent(c, CaptureService.class);
        i.setAction(ACTION_START_MP);
        i.putExtra(EXTRA_CODE, code);
        i.putExtra(EXTRA_DATA, data);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    public static void startSc(Context c) {
        Intent i = new Intent(c, CaptureService.class);
        i.setAction(ACTION_START_SC);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    public static void stop(Context c) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY_RUNNING, false).apply();
        alive = false;
        c.stopService(new Intent(c, CaptureService.class));
    }

    /** 以「服务真的活着」为准；prefs 里的标记可能因进程被杀而残留 */
    public static boolean running(Context c) {
        if (alive) return true;
        // 不活着但残留了标记 → 清掉，避免界面一直显示「监测中」
        SharedPreferences p = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        if (p.getBoolean(KEY_RUNNING, false)) {
            p.edit().putBoolean(KEY_RUNNING, false).apply();
        }
        return false;
    }

    public static String lastStrip(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_LAST, null);
    }

    /** 最近一次识别结果的一句话（界面直接显示） */
    public static String lastOcr(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_OCR, null);
    }

    /** 把一句识别结果记成「最近识别」（试截用；自动监测在 processFrame 里写） */
    public static void rememberOcr(Context c, String text) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY_OCR, text).putLong(KEY_OCR_AT, System.currentTimeMillis()).apply();
    }

    /** 某个识别任务（按任务 id）最近一次的结果文字；没有返回 null */
    public static String lastTask(Context c, String taskId) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_TASK_PREFIX + taskId, null);
    }

    public static String lastPublic(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_PUBLIC, null);
    }

    public static String lastFull(Context c) {
        return FrameStore.lastThumbPath(c);
    }

    /** 最近一次启动用的路线：sc / mp；没启动过返回 null */
    public static String lastRoute(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_ROUTE, null);
    }

    // ------------------------------------------------------------ 生命周期

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        alive = true;
        destroyed = false;
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String a = intent != null ? intent.getAction() : null;
        if (intent == null) {
            // 进程被系统杀掉后重启：Shizuku 截图路线可以自己恢复，投屏需要重新授权，不能假装还在监测
            if (pref().getBoolean(KEY_RUNNING, false) && "sc".equals(pref().getString(KEY_ROUTE, ""))) {
                a = ACTION_START_SC;
            } else {
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        if (ACTION_STOP.equals(a)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!ACTION_START_MP.equals(a) && !ACTION_START_SC.equals(a)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        route = ACTION_START_MP.equals(a) ? "mp" : "sc";
        startForeground(NOTI_ID, buildNotification(routeLabel() + " · 正在启动"));

        if (thread == null) {
            thread = new HandlerThread("cap");
            thread.start();
            bg = new Handler(thread.getLooper());
        } else {
            bg.removeCallbacksAndMessages(null);      // 重复启动：先清掉上一轮的任务
        }
        resetCounters();
        closeWatch.reset();                       // 重新开始监测：「见过游戏」「进程检查校准」都从头来
        lastProbeAt = 0;
        lastProbeLogged = Integer.MIN_VALUE;
        promptUp = false;
        ClosePrompt.cancel(this);                 // 上一轮挂着的「游戏已关闭」提醒不再有意义
        hub = VisionRuntime.hub(this);
        hub.resetAll();
        lastSceneId = "";
        ShellFrameSource.resetRaw();

        DisplayMetrics dm = realMetrics();
        w = dm.widthPixels;
        h = dm.heightPixels;
        dpi = dm.densityDpi;

        // 环境信息放到后台线程：Shell.detect() 可能要执行 su，不能卡主线程
        bg.post(new Runnable() {
            @Override public void run() {
                try {
                    Shell.detect();
                    FrameDebug.env(CaptureService.this, route);
                    if ("sc".equals(route) && !ShellFrameSource.ready()) {
                        FrameDebug.fail(CaptureService.this, "sc",
                                "Shizuku / root 不可用：" + Shell.detail + "。请先在工具里授权 Shizuku，或改用系统投屏");
                    }
                } catch (Throwable t) {
                    RunLog.i("体力助手", "环境检测失败：" + t);
                }
            }
        });

        if ("mp".equals(route)) {
            int code = intent != null ? intent.getIntExtra(EXTRA_CODE, 0) : 0;
            Intent data = intent != null ? (Intent) intent.getParcelableExtra(EXTRA_DATA) : null;
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            try {
                projection = mpm.getMediaProjection(code, data);
            } catch (Throwable t) {
                FrameDebug.fail(this, "mp", "获取投屏失败：" + t);
                RunLog.i("体力助手", "获取投屏失败：" + t);
            }
            if (projection == null) {
                FrameDebug.fail(this, "mp", "没有拿到投屏（授权数据无效或已过期）");
                stopSelf();
                return START_NOT_STICKY;
            }
            projection.registerCallback(new ProjCallback(), bg);
            startReader();
        }

        running = true;
        pref().edit().putString(KEY_ROUTE, route).putBoolean(KEY_RUNNING, true).apply();
        RunLog.i("体力助手", "取帧服务启动，路线=" + route);

        bg.postDelayed(poll, 1500);
        return "sc".equals(route) ? START_STICKY : START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        destroyed = true;
        running = false;
        alive = false;
        if (bg != null) bg.removeCallbacksAndMessages(null);
        pref().edit().putBoolean(KEY_RUNNING, false).apply();
        try { if (display != null) display.release(); } catch (Throwable ignored) { }
        try { if (reader != null) reader.close(); } catch (Throwable ignored) { }
        try { if (projection != null) projection.stop(); } catch (Throwable ignored) { }
        if (thread != null) thread.quitSafely();
        // 监视停了：还挂着的「游戏已关闭」提醒（弹窗 / 通知）不再有意义，撤掉
        ClosePrompt.cancel(this);
        // 监视停了：浮窗（如果开着）交给它自己的服务接着问游戏在不在前台；浮窗没开就由 HudService.sync 收起
        FloatHud.monitorStopped(this);
        HudService.sync(this);
        FrameDebug.info(this, "服务", "取帧服务已停止");
        RunLog.i("体力助手", "取帧服务停止");
        super.onDestroy();
    }

    private SharedPreferences pref() { return getSharedPreferences(PREF, Context.MODE_PRIVATE); }

    private void resetCounters() {
        framesOk = 0;
        framesFail = 0;
        failStreak = 0;
        lastShot = 0;
        lastBeat = 0;
        lastThumb = 0;
        lastFgAt = 0;
        lastStripSave = 0;
        lastFrameWall = 0;
        thumbWanted = true;
        lastNotiText = "";
        lastFgLogged = "\u0000";
        for (int i = 0; i < skips.length; i++) skips[i] = 0;
    }

    private DisplayMetrics realMetrics() {
        DisplayMetrics dm = new DisplayMetrics();
        ((WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
        return dm;
    }

    private String routeLabel() { return "mp".equals(route) ? "系统投屏" : "Shizuku 截图"; }

    // ------------------------------------------------------------ 轮询（后台线程）

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!running || destroyed) return;
            try {
                pollOnce();
            } catch (Throwable t) {
                FrameDebug.fail(CaptureService.this, "轮询", t.toString());
                RunLog.i("体力助手", "轮询失败：" + t);
            }
            if (running && !destroyed) bg.postDelayed(this, nextPollDelay());
        }
    };

    /** 在游戏里时，下一次轮询不晚于最近一个识别任务到期的时刻（否则 3 秒的节奏会被 2 秒一格的轮询拖成 4 秒） */
    private long nextPollDelay() {
        if ("sc".equals(route) && state == State.GAME && hub != null) {
            long d = hub.nextDelay(System.currentTimeMillis());
            if (d < POLL_MS) return Math.max(200, d);
        }
        return POLL_MS;
    }

    private void pollOnce() {
        long now = System.currentTimeMillis();

        // 1) 屏幕是否亮着
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean screenOn = pm == null || pm.isInteractive();

        // 2) 前台应用：Shizuku / root 可用时直接问系统，否则用使用记录的状态机。
        //    息屏、工具自己在前台时根本用不着（归类不看它），跳过；Shizuku 路线再按 FG_* 控制频率
        boolean shell = ShellFrameSource.ready();
        final State was = state;
        boolean needFg;
        if (!screenOn || App.uiVisible()) needFg = false;
        else if (!shell || !"sc".equals(route)) needFg = true;
        else if (was == State.SELF || was == State.OFF) needFg = true;       // 刚从这两种状态出来：缓存的前台是旧的，必须重问
        else if (was == State.GAME) {
            needFg = hub.nextDelay(now) == 0 && now - lastFgAt >= FG_FRESH_MS;
            if (!needFg && FloatHud.maskRects() != null && now - lastFgAt >= HUD_FG_MS) needFg = true;
        }
        else needFg = now - lastFgAt >= FG_IDLE_MS;
        String fg;
        if (needFg) {
            fg = GameWatch.refresh(this, shell);
            lastFgAt = now;
            noteForeground(fg);
        } else {
            fg = GameWatch.cachedPackage();
        }

        // 3) 归类（工具自己是否在前台，用界面生命周期判断，不依赖任何权限）
        State st;
        if (!screenOn) st = State.OFF;
        else if (App.uiVisible()) st = State.SELF;
        else if (GameWatch.isGame(fg)) st = State.GAME;
        else if (fg == null) st = State.UNKNOWN;
        else st = State.OTHER;
        if (st == State.GAME && was != State.GAME) hub.wake(now);     // 回到游戏：识别任务立刻到期、节奏重新从快档开始
        state = st;
        if (st != State.GAME) skips[st.ordinal()]++;
        MapRuntime.get(this).setGameForeground(st == State.GAME);

        // 游戏是不是关了：关了就立刻收起浮窗、问用户要不要关监测
        checkGameClosed(st, screenOn, now);

        // 游戏内浮窗：游戏在前台才显示；战斗中让开（面板收起、按钮变淡）
        FloatHud.update(this, st == State.GAME, VisionRuntime.flow().phase() == StaminaFlow.Phase.BATTLE, true);

        updateNotification(st, fg, now);
        heartbeat(now, fg);

        // 4) 取帧
        if ("sc".equals(route)) {
            pollShell(st, now);
        } else if (projection != null) {
            checkCanvas();        // 投屏的取帧在图像回调里；这里只负责随屏幕方向调画布
        }
    }

    // ------------------------------------------------------------ 游戏关闭检测

    /**
     * 每次轮询喂 CloseWatch 一条观察：这一轮前台是谁、游戏进程还在不在（只有 Shizuku / root 能查，查得稀，见 CloseWatch.probeEveryMs）。
     * 它判定「游戏关了」就：立刻收起浮窗（不等下一轮前台判断），再弹提醒问用户要不要关监测。
     * 游戏回到前台时，如果上一次的提醒还挂着，撤掉（用户已经回去玩了，没必要再问）。
     */
    private void checkGameClosed(State st, boolean screenOn, long now) {
        CloseWatch.Fg fg = st == State.GAME ? CloseWatch.Fg.GAME
                : st == State.SELF ? CloseWatch.Fg.SELF
                : st == State.OTHER ? CloseWatch.Fg.OTHER : CloseWatch.Fg.UNKNOWN;

        int probe = CloseWatch.NO_PROBE;
        long every = closeWatch.probeEveryMs(fg, screenOn);
        if (every > 0 && GameWatch.shellReady() && now - lastProbeAt >= every) {
            lastProbeAt = now;
            probe = GameWatch.processState(this);
            if (probe != lastProbeLogged) {              // 只记变化，不刷屏
                lastProbeLogged = probe;
                FrameDebug.info(this, "进程", "游戏进程："
                        + (probe == ProcProbe.ALIVE ? "在" : probe == ProcProbe.DEAD ? "没有" : "查不到（命令失败或列表不完整）")
                        + "（前台=" + fg + "，校准=" + (closeWatch.calibrated() ? "是" : "否") + "）");
            }
        }

        if (fg == CloseWatch.Fg.GAME && promptUp) {
            promptUp = false;
            ClosePrompt.cancel(this);
        }

        CloseWatch.Verdict v = closeWatch.observe(now, screenOn, fg, probe);
        if (v == CloseWatch.Verdict.NONE) return;

        FrameDebug.info(this, "游戏关闭", v == CloseWatch.Verdict.CLOSED
                ? "游戏进程已经没有了，收起浮窗并询问是否关闭监测"
                : "游戏离开前台超过 " + closeWatch.params.awayMs / 60000 + " 分钟（无法确认进程），收起浮窗并询问是否关闭监测");
        FloatHud.update(this, false, false, true);        // 浮窗立刻收起
        promptUp = ClosePrompt.show(this, v, closeWatch.params.awayMs);
    }

    private void pollShell(State st, long now) {
        if (!ShellFrameSource.ready()) {
            if (now - lastDetect > 10000) {
                lastDetect = now;
                Shell.detect();                  // 用户可能刚在 Shizuku 里点了允许
            }
            if (!ShellFrameSource.ready() && (st == State.GAME || st == State.UNKNOWN)
                    && now - lastShot >= SC_RETRY_MS) {
                lastShot = now;
                onShotFail("Shizuku / root 不可用：" + Shell.detail);
            }
            return;
        }
        // 到期的识别任务；没有任务到期就不取帧——取帧是最贵的一步，节奏由各任务的 Pacer 决定
        List<VisionTask> tasks = hub.due(now);
        boolean due;
        if (tasks.isEmpty()) due = false;
        else if (st == State.GAME) due = true;
        else if (st == State.UNKNOWN) due = now - lastShot >= UNKNOWN_FG_INTERVAL_MS;
        else due = false;
        if (!due) return;
        lastShot = now;

        boolean wantThumb = thumbWanted || now - lastThumb > THUMB_EVERY_MS;
        ShellFrameSource.Grab g = ShellFrameSource.grab(this, VisionHub.rois(tasks), VisionHub.sampleWidth(tasks), wantThumb);
        if (g.note != null) FrameDebug.info(this, "sc", g.note);
        if (g.frame == null) {
            hub.captureFailed(tasks, now);
            onShotFail(g.error);
            return;
        }
        failStreak = 0;
        if (wantThumb) {
            lastThumb = now;
            thumbWanted = false;
        }
        processFrame(g.frame, tasks, "sc", g.w + "x" + g.h + " " + g.how + " " + g.ms + "ms", g.ms, now);
    }

    private void onShotFail(String err) {
        framesFail++;
        failStreak++;
        FrameDebug.fail(this, "sc", err);
        long now = System.currentTimeMillis();
        if (failStreak >= SC_FAIL_NOTIFY && now - lastFailHint > 300000) {
            lastFailHint = now;
            notifyAction(NOTI_ID + 3, "Shizuku 截图失败",
                    shortText(err, 60) + "。点这里改用系统投屏", "mp", true);
        }
    }

    // ------------------------------------------------------------ 前台变化记录 / 心跳 / 通知

    private void noteForeground(String fg) {
        String key = (fg == null ? "未知" : fg) + "|" + GameWatch.cachedSource();
        if (key.equals(lastFgLogged)) return;
        lastFgLogged = key;
        String extra = "";
        if (fg == null && GameWatch.shellNote().length() > 0) extra = "；" + GameWatch.shellNote();
        FrameDebug.info(this, "前台",
                (fg == null ? "未知" : fg) + "（来源 " + GameWatch.cachedSource() + "）"
                        + (GameWatch.isGame(fg) ? " ← 游戏" : "")
                        + (fg != null && fg.equals(getPackageName()) ? " ← 工具自己" : "")
                        + extra);
    }

    private void heartbeat(long now, String fg) {
        if (now - lastBeat < 60000) return;
        lastBeat = now;
        FrameDebug.info(this, "心跳",
                "route=" + route + " 成功=" + framesOk + " 失败=" + framesFail
                        + " 跳过[自己/非游戏/息屏/未知]=" + skips[State.SELF.ordinal()] + "/"
                        + skips[State.OTHER.ordinal()] + "/" + skips[State.OFF.ordinal()] + "/"
                        + skips[State.UNKNOWN.ordinal()]
                        + " 最后一帧=" + (lastFrameWall == 0 ? "无" : hms(lastFrameWall))
                        + " 前台=" + (fg == null ? "未知" : fg)
                        + " ｜ 识别 " + hub.stats());
    }

    private void updateNotification(State st, String fg, long now) {
        String text;
        switch (st) {
            case GAME: text = "监测中 · 游戏在前台 · 已识别 " + framesOk + " 次"; break;
            case SELF: text = "待命 · 工具界面在前台"; break;
            case OFF: text = "待命 · 屏幕已关闭"; break;
            case UNKNOWN: text = "待命 · 前台未知（慢速取帧）"; break;
            default: text = "待命 · 前台不是游戏"; break;
        }
        text = routeLabel() + " · " + text;
        String sl = staminaLine(now);
        if (sl.length() > 0) text += " · " + sl;
        if (text.equals(lastNotiText) || now - lastNotiAt < 4000) return;
        lastNotiText = text;
        lastNotiAt = now;
        try {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTI_ID, buildNotification(text));
        } catch (Throwable ignored) { }
    }

    /** 通知里带一句原初之流的现状，不用打开工具就能看到；文字只在分钟级变化，不会频繁刷新通知 */
    private String staminaLine(long now) {
        try {
            StaminaState s = StaminaStore.tracker(this).snapshot()[Stamina.PRIMORDIAL];
            if (!s.hasValue()) return "";
            int cur = StaminaMath.estimate(s, now);
            int cap = s.cap();
            StringBuilder sb = new StringBuilder("原初之流 ").append(cur).append("/").append(cap);
            if (cur < cap) {
                long full = StaminaMath.fullIn(s, now);
                if (full >= 0) sb.append(" · 回满约 ").append(StaminaMath.hhmm(full));
            } else {
                sb.append(" · 已满");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    // ------------------------------------------------------------ 取到画面之后

    /**
     * 两条路线共用：把取到的画面交给识别框架，记录结果，按需留证据图。
     * frame 只含各任务需要的区域（不是整屏）；整屏缩略图已经在取帧那一层存好了。
     */
    private void processFrame(Frame frame, List<VisionTask> tasks, String tag, String detail, long captureMs, long now) {
        try {
            if (frame.fullBlack) {
                framesFail++;
                hub.captureFailed(tasks, now);
                FrameDebug.fail(this, tag, "整屏接近全黑（受保护画面、息屏，或投屏只共享了单个应用），已跳过");
                return;
            }
            List<VisionHub.Run> runs = hub.dispatch(frame, tasks, captureMs, now, VisionRuntime.log(this));
            StringBuilder text = new StringBuilder();
            boolean evidence = false, changed = false;
            SharedPreferences.Editor ed = pref().edit();
            for (VisionHub.Run r : runs) {
                Outcome o = r.outcome;
                if (o.text != null) {
                    if (text.length() > 0) text.append(" ｜ ");
                    text.append(o.text);
                    ed.putString(KEY_TASK_PREFIX + r.task.id(), o.text).putLong(KEY_TASK_PREFIX + r.task.id() + "_at", now);
                    if ("stamina".equals(r.task.id())) ed.putString(KEY_OCR, o.text).putLong(KEY_OCR_AT, now);
                }
                if ("maploc".equals(r.task.id())) {
                    String mt = o.text == null ? "" : o.text;
                    if (!mt.equals(lastMapText) || now - lastMapLogAt > 60000) {
                        lastMapText = mt; lastMapLogAt = now;
                        RunLog.i("地图", mt + " ｜ " + com.azp.defog.maplive.MapRuntime.get(this).statusText());
                    }
                    continue;
                }
                if (SceneTask.ID.equals(r.task.id())) {
                    // 认界面：「现在不在任何已知界面」是常态，不算失败、不留证据图；界面变了才记一行，连同当时的节奏
                    String sid = o.tag == null ? "" : o.tag;
                    if (!sid.equals(lastSceneId)) {
                        lastSceneId = sid;
                        FrameDebug.info(this, "界面", (sid.length() == 0 ? "不在已知界面" : o.text)
                                + " ｜ " + VisionRuntime.flow().describe(now));
                    }
                    evidence |= o.evidence;
                    continue;
                }
                evidence |= o.evidence;
                changed |= o.changed;
            }
            ed.apply();

            // 留证据图：没认出 / 读数变了 / 可疑时存；稳定读数最多每分钟存一张（预览用）。不再每帧都写盘。
            if (evidence || changed || now - lastStripSave >= STRIP_SAVE_MS) {
                Frame strip = frame.crop(StaminaTask.STRIP);
                if (strip != null) {
                    File f = FrameStore.saveStripPixels(this, strip.px, strip.w, strip.h, tag);
                    if (f == null) {
                        framesFail++;
                        return;
                    }
                    lastStripSave = now;
                }
            }
            framesOk++;
            lastFrameWall = now;
            String fg = GameWatch.cachedPackage();
            String line = detail + (text.length() == 0 ? "" : " · " + text) + " 前台=" + (fg == null ? "未知" : fg);
            // 有事（读数变了 / 没认出 / 可疑）每次都记；稳定的读数只由 ok() 每 30 秒记一行，不刷屏
            if (evidence || changed) FrameDebug.info(this, tag, line);
            else FrameDebug.ok(this, tag, line);
        } catch (Throwable t) {
            framesFail++;
            FrameDebug.fail(this, tag, "处理画面失败：" + t);
            RunLog.i("体力助手", "处理画面失败：" + t);
        }
    }

    // ------------------------------------------------------------ 路线 mp：系统投屏

    private final class ProjCallback extends MediaProjection.Callback {
        @Override public void onStop() {
            if (destroyed) return;
            FrameDebug.fail(CaptureService.this, "mp", "系统停止了屏幕捕获（在状态栏点了停止 / 切换了共享对象 / 被系统收回）");
            notifyAction(NOTI_ID + 2, "屏幕捕获已停止", "点这里重新授权，体力助手才能继续读数", null, true);
            stopSelf();
        }

        // Android 14+ 才会回调；不写 @Override，低版本照常编译运行
        public void onCapturedContentVisibilityChanged(boolean isVisible) {
            FrameDebug.info(CaptureService.this, "mp", "被共享的内容" + (isVisible ? "可见" : "不可见"));
        }

        public void onCapturedContentResize(int width, int height) {
            FrameDebug.info(CaptureService.this, "mp", "被共享的内容尺寸 " + width + "x" + height);
        }
    }

    private ImageReader newReader(int rw, int rh) {
        ImageReader r = ImageReader.newInstance(rw, rh, PixelFormat.RGBA_8888, 2);
        r.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override public void onImageAvailable(ImageReader rd) {
                Image img = null;
                try {
                    img = rd.acquireLatestImage();
                    if (img == null) return;
                    long now = System.currentTimeMillis();
                    State st = state;
                    if (hub == null || hub.nextDelay(now) > 0) return;        // 没有任务到期：这一帧直接丢掉（不分配任何东西）
                    boolean take = st == State.GAME
                            || (st == State.UNKNOWN && now - lastShot >= UNKNOWN_FG_INTERVAL_MS);
                    if (!take) return;                       // 工具自己 / 别的应用 / 息屏：不识别
                    List<VisionTask> tasks = hub.due(now);
                    if (tasks.isEmpty()) return;
                    lastShot = now;
                    boolean wantThumb = thumbWanted || now - lastThumb > THUMB_EVERY_MS;
                    Frame fr;
                    if (wantThumb) {
                        Bitmap full = imageToBitmap(img);                 // 缩略图需要整屏，几分钟才一次
                        try {
                            FrameStore.saveThumb(CaptureService.this, full, true);
                            fr = VisionRuntime.fromBitmap(full, VisionHub.rois(tasks), VisionHub.sampleWidth(tasks));
                        } finally {
                            full.recycle();
                        }
                        lastThumb = now;
                        thumbWanted = false;
                    } else {
                        fr = VisionRuntime.fromImage(img, VisionHub.rois(tasks), VisionHub.sampleWidth(tasks));    // 只读需要的区域和缩略图用到的点，不建整屏 Bitmap
                    }
                    long ms = System.currentTimeMillis() - now;
                    processFrame(fr, tasks, "mp", img.getWidth() + "x" + img.getHeight() + " " + ms + "ms", ms, now);
                } catch (Throwable t) {
                    FrameDebug.fail(CaptureService.this, "mp", "取帧失败：" + t);
                    RunLog.i("体力助手", "取帧失败：" + t);
                } finally {
                    if (img != null) img.close();
                }
            }
        }, bg);
        return r;
    }

    private void startReader() {
        try {
            reader = newReader(w, h);
            display = projection.createVirtualDisplay("azp-cap", w, h, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, bg);
            FrameDebug.info(this, "mp", "投屏画布 " + w + "x" + h + "@" + dpi);
        } catch (Throwable t) {
            FrameDebug.fail(this, "mp", "创建投屏失败：" + t);
            RunLog.i("体力助手", "创建投屏失败：" + t);
            stopSelf();
        }
    }

    /**
     * 屏幕方向 / 尺寸变了就调整画布。
     * 1.3G 的画布在服务启动时按竖屏定死，之后游戏转横屏，画面被缩进画布中间、四周是黑边，
     * 按「右上角 30%×15%」裁出来的就是黑边。
     */
    private void checkCanvas() {
        if (display == null) return;
        DisplayMetrics dm = realMetrics();
        if (dm.widthPixels == w && dm.heightPixels == h) return;
        int nw = dm.widthPixels, nh = dm.heightPixels, nd = dm.densityDpi;
        try {
            ImageReader nr = newReader(nw, nh);
            display.setSurface(nr.getSurface());
            display.resize(nw, nh, nd);
            ImageReader old = reader;
            reader = nr;
            if (old != null) old.close();
            thumbWanted = true;
            FrameDebug.info(this, "mp", "屏幕方向/尺寸变化：画布 " + w + "x" + h + " → " + nw + "x" + nh);
        } catch (Throwable t) {
            FrameDebug.fail(this, "mp", "调整画布失败：" + t);
        }
        w = nw;
        h = nh;
        dpi = nd;     // 失败也按新尺寸记，避免每 2 秒重复失败；日志里已经有原因
    }

    /** Image → Bitmap，去掉行尾填充 */
    private Bitmap imageToBitmap(Image img) {
        Image.Plane p = img.getPlanes()[0];
        ByteBuffer buf = p.getBuffer();
        int rowStride = p.getRowStride();
        int pixStride = p.getPixelStride();
        int imgW = img.getWidth();
        int imgH = img.getHeight();
        int paddedW = rowStride / Math.max(1, pixStride);          // 含行尾填充的实际宽度
        Bitmap padded = Bitmap.createBitmap(paddedW, imgH, Bitmap.Config.ARGB_8888);
        buf.rewind();
        padded.copyPixelsFromBuffer(buf);
        if (paddedW == imgW) return padded;
        Bitmap full = Bitmap.createBitmap(padded, 0, 0, imgW, imgH);
        padded.recycle();
        return full;
    }

    // ------------------------------------------------------------ 通知

    private NotificationManager nm() {
        return (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
    }

    private int piFlags() {
        return Build.VERSION.SDK_INT >= 23
                ? (PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
                : PendingIntent.FLAG_UPDATE_CURRENT;
    }

    /**
     * 需要用户点一下的提示（重新授权 / 改用投屏）。
     * 用单独的高重要性渠道：1.3G 复用了「待命」那个低重要性渠道，提示不弹出来，用户根本看不到。
     */
    private void notifyAction(int id, String title, String text, String setRoute, boolean autoMp) {
        try {
            NotificationManager nm = nm();
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CH_ALERT, "体力助手提示",
                        NotificationManager.IMPORTANCE_HIGH));
            }
            Intent open = new Intent(this, StaminaActivity.class);
            open.putExtra(EXTRA_AUTO_MP, autoMp);
            if (setRoute != null) open.putExtra(EXTRA_SET_ROUTE, setRoute);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, id, open, piFlags());
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CH_ALERT) : new Notification.Builder(this);
            b.setContentTitle(title).setContentText(text)
                    .setSmallIcon(R.mipmap.ic_launcher).setAutoCancel(true).setContentIntent(pi);
            nm.notify(id, b.build());
        } catch (Throwable t) {
            FrameDebug.fail(this, "通知", "发提示失败：" + t);
        }
    }

    private Notification buildNotification(String text) {
        NotificationManager nm = nm();
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CH, "体力助手", NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, StaminaActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags());
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        b.setContentTitle("蓝色星原工具箱").setContentText(text)
                .setSmallIcon(R.mipmap.ic_launcher).setOngoing(true).setContentIntent(pi);
        return b.build();
    }

    // ------------------------------------------------------------ 小工具

    private static String hms(long ts) {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(ts));
    }

    private static String shortText(String s, int max) {
        if (s == null) return "";
        s = s.replace("\n", " ");
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }
}