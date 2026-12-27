package com.azp.defog.overlay;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.azp.defog.RunLog;
import com.azp.defog.maplive.MapRuntime;

import java.util.ArrayList;
import java.util.List;

/**
 * 游戏内浮窗：一个圆按钮（点开面板）+ 一块挂在按钮下方的面板。设计见 docs/浮窗设计.md。
 *
 * 谁来调：谁在跑谁调——屏幕识别监视（CaptureService）开着时由它每次轮询告诉浮窗「游戏在不在前台、是不是在战斗中」，
 * 没开时由浮窗自己的后台服务（HudService）只问「游戏在不在前台」。浮窗据此自己决定显示 / 隐藏。
 * 窗口：TYPE_APPLICATION_OVERLAY，FLAG_NOT_FOCUSABLE（不抢焦点、不吃返回键、不顶掉游戏的前台判断），
 *       只覆盖按钮和面板各自那一小块，其余屏幕的触摸照常交给游戏。
 * 线程：对外的静态方法可以在任意线程调用，窗口操作都投递到主线程。
 */
public final class FloatHud {

    private static final String TAG = "浮窗";
    private static final long LONG_PRESS_MS = 600;
    private static final long ERROR_BACKOFF_MS = 60 * 1000L;

    // ------------------------------------------------------------ 对外（任意线程）

    private static FloatHud inst;
    private static volatile float[][] mask;
    private static volatile String status = "未启用";
    private static volatile String lastError = "";
    private static volatile boolean monitorOn;
    private static volatile boolean fullOpen;

    private static synchronized FloatHud get(Context c) {
        if (inst == null) inst = new FloatHud(c.getApplicationContext());
        return inst;
    }

    /**
     * 每次轮询调一次：游戏在不在前台、是不是在战斗中、屏幕识别监视开着没有。便宜，不会重复建窗口。
     * 监视没开时面板里会多一个「开启屏幕识别」按钮（见 StaminaPage）。
     */
    public static void update(Context c, boolean gameForeground, boolean battle, boolean monitor) {
        FloatHud h = get(c);
        h.wantGame = gameForeground;
        h.wantBattle = battle;
        monitorOn = monitor;
        h.main.post(h.applyRun);
    }

    /** 屏幕识别监视现在开着没有（面板据此决定显示读数还是「开启屏幕识别」按钮） */
    public static boolean monitorOn() { return monitorOn; }

    /** 监视停了：只改这一个状态，浮窗显示不显示还是由游戏前台状态决定（浮窗自己的服务接着问） */
    public static void monitorStopped(Context c) {
        monitorOn = false;
        get(c).main.post(get(c).applyRun);
    }

    /** 开关 / 权限变了：让浮窗按最新设置重新判断一次（不重建窗口） */
    public static void poke(Context c) {
        FloatHud h = get(c);
        h.main.post(h.applyRun);
    }

    /** 在屏幕上预览 ms 毫秒（展开状态，不管游戏在不在前台、开关开没开，只要有权限） */
    public static void preview(Context c, long ms) {
        FloatHud h = get(c);
        h.previewUntil = System.currentTimeMillis() + ms;
        h.main.post(h.applyRun);
    }

    /**
     * 暂时隐藏 ms 毫秒（过后自己恢复）。录制界面样本时用：浮窗会被截进样本，样本里不能有它。
     * 调用后窗口在主线程上很快移除，截图前请再等几百毫秒。
     */
    public static void suspend(Context c, long ms) {
        FloatHud h = get(c);
        h.suspendUntil = System.currentTimeMillis() + ms;
        h.main.post(h.applyRun);
        h.main.postDelayed(h.applyRun, ms + 100);
    }

    /** 监测停止 / 服务销毁：移除所有窗口 */
    public static void shutdown(Context c) {
        FloatHud h = get(c);
        h.wantGame = false;
        h.wantBattle = false;
        h.previewUntil = 0;
        h.main.post(h.applyRun);
    }

    /** 立刻重建（改了尺寸档 / 位置之后调） */
    public static void rebuild(Context c) {
        final FloatHud h = get(c);
        h.main.post(new Runnable() {
            @Override public void run() { h.hide(); h.apply(); }
        });
    }

    /**
     * 点浮窗里的小地图：展开成全屏地图（联网星图 / 本地迷雾地图，FullMapWindow）。游戏不在前台 / 浮窗没显示时什么都不做。
     * 全屏地图在小地图的位置留一个透明圆孔，定位照常进行；点它的「返回」回到原来的浮窗。
     */
    public static void openFullMap(Context c) {
        FloatHud h = get(c);
        h.main.post(h.openFullRun);
    }

    /** 全屏地图现在开着没有 */
    public static boolean fullMapOpen() { return fullOpen; }

    /** 浮窗现在占着的区域（占屏幕宽 / 高的比例，每项 {左,上,右,下}）；没显示返回 null。给界面识别做屏蔽区用 */
    public static float[][] maskRects() { return mask; }

    /** 一句话状态，工具里显示 */
    public static String status() { return status; }

    /** 最近一次出错的原因（空 = 没出过错） */
    public static String lastError() { return lastError; }

    // ------------------------------------------------------------ 内部状态（主线程）

    private final Context app;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<HudPage> pages = new ArrayList<HudPage>();
    private StaminaPage staminaPage;

    private volatile boolean wantGame, wantBattle;
    private volatile long previewUntil, suspendUntil;
    private long errorUntil;

    private boolean added, panelAdded, expanded, pinned, battle, shownMonitor;
    private HudGeometry geo;
    private float centerX;
    private HudButtonView btn;
    private HudPanelView panel;
    private FrameLayout panelBox;            // 面板窗口：底层可以垫联网星图，画布在最上层
    private FullMapWindow full;
    private boolean fullAdded;
    private WindowManager.LayoutParams lpB, lpP;
    private int slop;

    private final Runnable applyRun = new Runnable() { @Override public void run() { apply(); } };
    private final Runnable openFullRun = new Runnable() { @Override public void run() { openFull(); } };
    private final Runnable tickRun = new Runnable() {
        @Override public void run() {
            if (!added) return;
            if (!fullAdded) refresh();        // 全屏地图盖着时，背后的面板不用刷
            boolean mapPage = expanded && panel != null && panel.page() instanceof MapPage;
            main.postDelayed(this, mapPage ? 500 : (expanded ? 1000 : 3000));
        }
    };
    private final Runnable autoRun = new Runnable() {
        @Override public void run() { if (expanded && !pinned && !fullAdded) collapse(); }
    };
    private final Runnable longRun = new Runnable() {
        @Override public void run() { longPressed = true; togglePin(); }
    };
    private boolean longPressed;

    private FloatHud(Context app) {
        this.app = app;
        this.wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
    }

    // ------------------------------------------------------------ 显示 / 隐藏

    private void apply() {
        long now = System.currentTimeMillis();
        boolean preview = now < previewUntil;
        boolean granted = OverlayPermission.granted(app);
        boolean on = HudPrefs.enabled(app);
        boolean want = granted && ((on && wantGame) || preview);
        if (want && now < errorUntil) want = false;
        if (now < suspendUntil) want = false;

        if (want && added) {
            // 屏幕尺寸或尺寸档变了：重建
            DisplayMetrics dm = realMetrics();
            if (geo == null || dm.widthPixels != geo.screenW || dm.heightPixels != geo.screenH
                    || HudPrefs.scaleIdx(app) != geo.scaleIdx) {
                hide();
            }
        }
        if (want && !added) show(preview);
        else if (!want && added) hide();

        if (added) setBattle(wantBattle && !preview);
        if (panelAdded && panel != null && shownMonitor != monitorOn) {
            shownMonitor = monitorOn;           // 监视开 / 关了：面板里的按钮要跟着变，不等下一次 1 秒刷新
            panel.invalidate();
        }
        if (preview) main.postDelayed(applyRun, Math.max(200, previewUntil - now + 50));

        if (!on && !preview) status = "未启用";
        else if (!granted) status = "没有「显示在其他应用上层」权限";
        else if (now < errorUntil) status = "显示失败：" + lastError;
        else if (added) status = expanded ? "显示中（面板已展开）" : "显示中（已收起）";
        else if (!wantGame) status = "已启用，等游戏进入前台";
        else status = lastError.length() > 0 ? "未显示：" + lastError : "已启用";
    }

    private DisplayMetrics realMetrics() {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        return dm;
    }

    private void show(boolean asPreview) {
        DisplayMetrics dm = realMetrics();
        if (!HudGeometry.usable(dm.widthPixels, dm.heightPixels)) {
            lastError = "屏幕现在不是横屏（" + dm.widthPixels + "×" + dm.heightPixels + "），先不显示";
            return;
        }
        geo = new HudGeometry(dm.widthPixels, dm.heightPixels, HudPrefs.scaleIdx(app));
        float t = HudPrefs.pos(app);
        if (t < 0) t = geo.defaultT();
        centerX = geo.centerX(t);
        slop = ViewConfiguration.get(app).getScaledTouchSlop();

        if (pages.isEmpty()) {
            staminaPage = new StaminaPage(app);
            pages.add(staminaPage);
            pages.add(new MapPage(app));
        }
        final float us = geo.u * geo.k;
        btn = new HudButtonView(app, us);
        btn.setOnTouchListener(buttonTouch);
        panel = new HudPanelView(app, us, pages, new Runnable() {
            @Override public void run() { restartAuto(); }
        });
        panelBox = new FrameLayout(app);
        panelBox.addView(panel, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        for (HudPage p : pages) p.setBox(panelBox, us);
        lpB = params(geo.buttonRect(centerX));
        try {
            wm.addView(btn, lpB);
        } catch (Throwable t2) {
            fail(t2);
            btn = null;
            panel = null;
            return;
        }
        added = true;
        shownMonitor = monitorOn;
        lastError = "";
        expanded = false;
        pinned = false;
        battle = false;
        refresh();
        updateMask();
        main.removeCallbacks(tickRun);
        main.postDelayed(tickRun, 3000);
        RunLog.i(TAG, "浮窗已显示（屏幕 " + dm.widthPixels + "×" + dm.heightPixels + "，尺寸档 "
                + HudGeometry.SCALE_NAMES[geo.scaleIdx] + "，中心 x=" + Math.round(centerX) + "px）");
        if (asPreview) expand();
    }

    private void hide() {
        closeFull();
        main.removeCallbacks(tickRun);
        main.removeCallbacks(autoRun);
        main.removeCallbacks(longRun);
        removePanel();
        if (btn != null) {
            try { wm.removeViewImmediate(btn); } catch (Throwable ignored) { }
        }
        if (added) RunLog.i(TAG, "浮窗已移除");
        btn = null;
        panel = null;
        added = false;
        expanded = false;
        pinned = false;
        mask = null;
    }

    private void fail(Throwable t) {
        lastError = (t instanceof SecurityException || t.getClass().getSimpleName().contains("BadToken"))
                ? "系统不允许显示悬浮窗（权限被收回或被系统限制）" : String.valueOf(t);
        errorUntil = System.currentTimeMillis() + ERROR_BACKOFF_MS;
        RunLog.i(TAG, "显示浮窗失败：" + t);
    }

    private WindowManager.LayoutParams params(float[] r) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                Math.round(r[2] - r[0]), Math.round(r[3] - r[1]),
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        p.x = Math.round(r[0]);
        p.y = Math.round(r[1]);
        if (Build.VERSION.SDK_INT >= 28) {
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        p.setTitle("AzpHud");
        return p;
    }

    // ------------------------------------------------------------ 展开 / 收起 / 钉住 / 战斗

    private void expand() {
        if (!added || expanded) return;
        lpP = params(geo.panelRect(centerX));
        try {
            wm.addView(panelBox, lpP);
        } catch (Throwable t) {
            fail(t);
            hide();
            return;
        }
        panelAdded = true;
        expanded = true;
        btn.setOn(true);
        panel.page().onShow();
        refresh();
        updateMask();
        restartAuto();
        main.removeCallbacks(tickRun);
        main.postDelayed(tickRun, 1000);
    }

    private void collapse() {
        if (!added || !expanded) return;
        removePanel();
        expanded = false;
        pinned = false;
        btn.setOn(false);
        btn.setPinned(false);
        main.removeCallbacks(autoRun);
        updateMask();
        main.removeCallbacks(tickRun);
        main.postDelayed(tickRun, 3000);
    }

    private void removePanel() {
        if (panelAdded && panel != null) {
            try { panel.page().onHide(); } catch (Throwable ignored) { }
            try { wm.removeViewImmediate(panelBox); } catch (Throwable ignored) { }
        }
        panelAdded = false;
    }

    private void togglePin() {
        if (!added) return;
        if (!expanded) expand();
        if (!expanded) return;
        pinned = !pinned;
        btn.setPinned(pinned);
        try { btn.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); } catch (Throwable ignored) { }
        restartAuto();
    }

    private void restartAuto() {
        main.removeCallbacks(autoRun);
        int sec = HudPrefs.autoSeconds(app);
        if (expanded && !pinned && !fullAdded && sec > 0) main.postDelayed(autoRun, sec * 1000L);
    }

    private void setBattle(boolean b) {
        if (fullAdded) return;       // 全屏地图盖着屏幕，这时读到的「战斗」不可信
        if (b == battle) return;
        battle = b;
        if (btn != null) btn.setDim(b);
        if (b && expanded) collapse();          // 进战斗：面板收起（钉住的也收），按钮变淡
    }

    // ------------------------------------------------------------ 刷新 / 屏蔽区

    private void refresh() {
        if (staminaPage == null || btn == null) return;
        long now = System.currentTimeMillis();
        for (HudPage p : pages) p.tick(now);
        HudData d = staminaPage.data();
        btn.set(d.big, d.dot);
        if (panelAdded && panel != null) panel.invalidate();
    }

    private void updateMask() {
        if (fullAdded) { mask = new float[][]{{0f, 0f, 1f, 1f}}; return; }     // 全屏：整个屏幕都是我们的
        mask = added && geo != null ? geo.occupiedFractions(centerX, panelAdded) : null;
    }

    // ------------------------------------------------------------ 全屏迷雾地图

    private WindowManager.LayoutParams fullParams(DisplayMetrics dm) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                dm.widthPixels, dm.heightPixels,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        p.x = 0;
        p.y = 0;
        if (Build.VERSION.SDK_INT >= 28) {
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        p.setTitle("AzpFullMap");
        return p;
    }

    private void openFull() {
        if (!added || fullAdded) return;
        MapRuntime rt = MapRuntime.get(app);
        if (!rt.hasMap()) {
            toast("还没有导入地图包：到工具的「地图」页导入普罗米利亚星图");
            return;
        }
        DisplayMetrics dm = realMetrics();
        FullMapWindow v = null;
        try {
            v = new FullMapWindow(app, dm.heightPixels, new Runnable() {
                @Override public void run() { closeFull(); }
            });
            wm.addView(v, fullParams(dm));
        } catch (Throwable t) {
            RunLog.i(TAG, "展开全屏地图失败：" + t);
            toast("展开全屏地图失败：" + t);
            if (v != null) v.destroy();
            if (panelAdded && panel != null) panel.page().onShow();     // 联网星图还给小窗
            return;
        }
        full = v;
        fullAdded = true;
        fullOpen = true;
        rt.setCovered(true);             // 小地图处留了透明圆孔：定位照常，大地图校准暂停
        main.removeCallbacks(autoRun);   // 面板别在背后自己收起
        updateMask();
        RunLog.i(TAG, "全屏地图已展开");
    }

    private void closeFull() {
        if (!fullAdded) return;
        if (full != null) {
            try { wm.removeViewImmediate(full); } catch (Throwable ignored) { }
            full.destroy();
        }
        full = null;
        fullAdded = false;
        fullOpen = false;
        try { MapRuntime.get(app).setCovered(false); MapRuntime.get(app).flush(); } catch (Throwable ignored) { }
        updateMask();
        if (panelAdded && panel != null) { panel.page().onShow(); panel.invalidate(); }   // 小窗把联网星图接回来
        restartAuto();
        RunLog.i(TAG, "全屏地图已关闭，回到浮窗");
    }

    private void toast(String s) {
        try { Toast.makeText(app, s, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ 按钮的手势

    private float downX, startCenter;
    private boolean dragging;

    private final View.OnTouchListener buttonTouch = new View.OnTouchListener() {
        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    startCenter = centerX;
                    dragging = false;
                    longPressed = false;
                    main.postDelayed(longRun, LONG_PRESS_MS);
                    restartAuto();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downX;
                    if (!dragging && Math.abs(dx) > slop) {
                        dragging = true;
                        main.removeCallbacks(longRun);
                    }
                    if (dragging) moveTo(startCenter + dx);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    main.removeCallbacks(longRun);
                    if (dragging) {
                        HudPrefs.setPos(app, geo.tOf(centerX));
                    } else if (!longPressed) {
                        if (expanded) collapse(); else expand();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(longRun);
                    return true;
                default:
                    return true;
            }
        }
    };

    /** 拖动：只改横向位置，夹在可拖动范围内；按钮和面板一起动 */
    private void moveTo(float cx) {
        if (!added) return;
        centerX = geo.clampCenter(cx);
        float[] b = geo.buttonRect(centerX);
        lpB.x = Math.round(b[0]);
        try { wm.updateViewLayout(btn, lpB); } catch (Throwable ignored) { }
        if (panelAdded && lpP != null) {
            float[] p = geo.panelRect(centerX);
            lpP.x = Math.round(p[0]);
            try { wm.updateViewLayout(panelBox, lpP); } catch (Throwable ignored) { }
        }
        updateMask();
    }
}
