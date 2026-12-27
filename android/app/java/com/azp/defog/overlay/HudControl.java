package com.azp.defog.overlay;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import com.azp.defog.RunLog;
import com.azp.defog.Shell;
import com.azp.defog.stamina.CaptureService;
import com.azp.defog.stamina.FrameDebug;
import com.azp.defog.stamina.GameWatch;
import com.azp.defog.stamina.ShellFrameSource;
import com.azp.defog.stamina.StaminaActivity;
import com.azp.defog.ui.UiDialog;

/**
 * 浮窗的「操作」集中在这里：打开 / 关闭、要权限、一句话状态、从浮窗里开启屏幕识别。
 * 主界面的浮窗卡片、浮窗设置页、体力助手页、浮窗面板里的按钮都调它，所以只有一份逻辑、一份风险说明。
 *
 * 带 Activity 参数的方法要在主线程调用（会弹窗、跳设置页）；带 Context 参数的可以在任意线程。
 */
public final class HudControl {

    private HudControl() { }

    private static final String TAG = "浮窗";

    /** 第一次开启前要看一遍的说明（不读取游戏、不改游戏，但它是第三方窗口，要讲清楚） */
    public static final String NOTICE =
            "浮窗是盖在游戏上的一个小窗口，只显示本工具算出来的原初之流数字，不读取、不修改游戏，也不做任何自动操作。\n\n"
            + "需要注意：它是第三方窗口。游戏的反作弊是否检测「覆盖层」没有公开资料，监测用的截屏识别本来就有同类风险，"
            + "浮窗不会明显增加，但也无法保证不被判定。介意的话请保持关闭。";

    public interface Done { void done(boolean enabled); }

    // ------------------------------------------------------------ 状态

    /** 能不能判断「游戏在不在前台」：Shizuku / root，或「使用情况访问」二选一 */
    public static boolean canDetectGame(Context c) {
        return GameWatch.shellReady() || GameWatch.hasUsageAccess(c);
    }

    /** 主界面卡片上的一句话：缺什么就直说缺什么 */
    public static String summary(Context c) {
        if (!HudPrefs.enabled(c)) return "已关闭 · 开启后，游戏里会出现一颗显示原初之流的小圆按钮";
        if (!OverlayPermission.granted(c)) return "已开启，但还缺「显示在其他应用上层」权限";
        if (!canDetectGame(c)) return "已开启，但无法判断游戏是否在前台：需要 Shizuku / root，或开启「使用情况访问」";
        return "已开启 · 游戏在前台时显示 · 屏幕识别：" + (CaptureService.running(c) ? "运行中" : "未开启（浮窗里有按钮）");
    }

    /** 开启浮窗并拿到权限之后，如果还不能判断游戏在不在前台，提醒去开「使用情况访问」（有 Shizuku / root 就不需要） */
    public static void hintUsageAccessIfNeeded(final Activity a) {
        if (!HudPrefs.enabled(a) || !OverlayPermission.granted(a) || canDetectGame(a)) return;
        new UiDialog.Builder(a)
                .setTitle("还差一步：判断游戏在前台")
                .setTone(UiDialog.Tone.WARN)
                .setMessage("浮窗只在游戏处于前台时出现，所以需要知道游戏在不在前台。\n"
                        + "没有 Shizuku / root 时，请开启「使用情况访问」（只在本机读取，不上传）。")
                .setPositiveButton("去开启", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { openUsageAccess(a); }
                })
                .setNegativeButton("稍后", null)
                .show();
    }

    // ------------------------------------------------------------ 开关

    /**
     * 打开 / 关闭浮窗。开启：第一次先弹说明，同意后启用、启动浮窗服务；requestPermission 为 true 时接着要权限。
     * 关闭：立刻关掉并收起浮窗。回调告诉调用方最后的开关状态（取消说明弹窗 = 仍然关闭）。
     */
    public static void setEnabled(final Activity a, boolean on, final boolean requestPermission, final Done cb) {
        if (!on) {
            HudPrefs.setEnabled(a, false);
            HudService.sync(a);
            FloatHud.rebuild(a);
            if (cb != null) cb.done(false);
            return;
        }
        if (HudPrefs.noticed(a)) {
            enableNow(a, requestPermission, cb);
            return;
        }
        Dialog dlg = new UiDialog.Builder(a)
                .setTitle("开启游戏内浮窗")
                .setTone(UiDialog.Tone.WARN)
                .setMessage(NOTICE)
                .setPositiveButton("我知道了，开启", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        HudPrefs.setNoticed(a);
                        enableNow(a, requestPermission, cb);
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { if (cb != null) cb.done(false); }
                })
                .show();
        dlg.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface x) { if (cb != null) cb.done(false); }
        });
    }

    private static void enableNow(Activity a, boolean requestPermission, Done cb) {
        HudPrefs.setEnabled(a, true);
        HudService.sync(a);
        FloatHud.rebuild(a);
        if (requestPermission && !OverlayPermission.granted(a)) grantOverlay(a, null);
        if (cb != null) cb.done(true);
    }

    // ------------------------------------------------------------ 权限

    /** 有 Shizuku / root 先试着直接授权（没有任何弹窗）；不行就跳系统的设置页。授权后自动启动浮窗服务。 */
    public static void grantOverlay(final Activity a, final Runnable after) {
        if (OverlayPermission.granted(a)) {
            HudService.sync(a);
            if (after != null) after.run();
            return;
        }
        final Context app = a.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    Shell.detect();
                    if (OverlayPermission.canGrantViaShell()) ok = OverlayPermission.grantViaShell(app);
                } catch (Throwable ignored) { }
                final boolean done = ok;
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (a.isFinishing()) return;
                        if (done) {
                            toast(app, "已通过 Shizuku 授权");
                            HudService.sync(app);
                            FloatHud.rebuild(app);
                        } else {
                            try {
                                a.startActivity(OverlayPermission.settingsIntent(app));
                                toast(app, "请在设置里打开「允许显示在其他应用上层」");
                            } catch (Throwable t) {
                                toast(app, "打不开设置页：" + t);
                            }
                        }
                        if (after != null) after.run();
                    }
                });
            }
        }).start();
    }

    /** 「使用情况访问」设置页（没有 Shizuku / root 时，靠它判断游戏在不在前台） */
    public static void openUsageAccess(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
        } catch (Throwable t) {
            toast(a, "打不开设置页，请手动到系统设置里开启「使用情况访问」");
        }
    }

    // ------------------------------------------------------------ 屏幕识别监视联动（体力助手页「开始监测」用）

    /**
     * 点「开始监测」之后、真正开始之前：浮窗还没开、也没问过，就问一次要不要同时开。
     * 选「开启浮窗」只是把开关打开（这时不要权限：监测的授权框可能马上要弹，两个系统页面不能抢）；
     * 权限在监测启动之后由 {@link #afterMonitorStarted} 去要。选「先不用」不再问。
     */
    public static void askOnMonitorStart(final Activity a, final Runnable next) {
        if (HudPrefs.enabled(a) || HudPrefs.askedOnStart(a)) {
            next.run();
            return;
        }
        Dialog dlg = new UiDialog.Builder(a)
                .setTitle("同时开启游戏内浮窗？")
                .setIcon("tv")
                .setMessage("监测开始后，游戏里可以显示一颗圆按钮，点开就能看到原初之流、倒计时和回满时间，不用切回工具。\n\n"
                        + "需要「显示在其他应用上层」权限；以后也可以在主界面的「游戏内浮窗」里开关。")
                .setPositiveButton("开启浮窗", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        HudPrefs.setAskedOnStart(a);
                        setEnabled(a, true, false, new Done() {
                            @Override public void done(boolean enabled) { next.run(); }
                        });
                    }
                })
                .setNegativeButton("先不用", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        HudPrefs.setAskedOnStart(a);
                        next.run();
                    }
                })
                .show();
        dlg.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface x) { next.run(); }
        });
    }

    /**
     * 监测已经启动（Shizuku 截图：马上；系统投屏：授权通过之后）：浮窗开着却没有权限，就在这时去要。
     * 有 Shizuku / root 时是静默授权；没有就跳设置页。
     * @return true = 正在跳设置页 / 等授权，调用方不要马上关掉自己的界面
     */
    public static boolean afterMonitorStarted(Activity a) {
        if (HudPrefs.enabled(a) && !OverlayPermission.granted(a)) {
            grantOverlay(a, null);
            return true;
        }
        HudService.sync(a);
        return false;
    }

    // ------------------------------------------------------------ 浮窗面板里的「开启屏幕识别」按钮

    /**
     * 用户在游戏里点了浮窗上的「开启屏幕识别」。
     * Shizuku 截图路线没有任何授权弹窗，直接启动监视，用户不用离开游戏；
     * 需要授权（系统投屏 / Shizuku 没就绪 / 系统不让后台启动服务）就打开体力助手页，由它带用户走完授权，成功后自己关掉。
     */
    public static void startMonitorFromOverlay(final Context c) {
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                try { Shell.detect(); } catch (Throwable ignored) { }
                SharedPreferences p = app.getSharedPreferences(CaptureService.PREF, Context.MODE_PRIVATE);
                String route = p.getString(CaptureService.KEY_ROUTE_USER, "auto");
                boolean sc = !"mp".equals(route) && ShellFrameSource.ready();
                if (sc) {
                    try {
                        CaptureService.startSc(app);
                        FrameDebug.info(app, TAG, "浮窗按钮：已开启屏幕识别（Shizuku 截图）");
                        return;
                    } catch (Throwable t) {
                        FrameDebug.fail(app, TAG, "浮窗按钮直接开启失败，改走工具界面：" + t);
                    }
                }
                try {
                    Intent i = new Intent(app, StaminaActivity.class);
                    i.putExtra(StaminaActivity.EXTRA_START_MONITOR, true);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    app.startActivity(i);
                    FrameDebug.info(app, TAG, "浮窗按钮：打开体力助手页去授权屏幕识别");
                } catch (Throwable t) {
                    FrameDebug.fail(app, TAG, "打不开体力助手页：" + t);
                    RunLog.i(TAG, "浮窗按钮打不开体力助手页：" + t);
                    toast(app, "打不开工具界面，请手动打开工具开启屏幕识别");
                }
            }
        }).start();
    }

    // ------------------------------------------------------------ 小工具

    static void toast(final Context c, final String s) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() { Toast.makeText(c.getApplicationContext(), s, Toast.LENGTH_SHORT).show(); }
        });
    }
}
