package com.azp.defog.overlay;

import android.app.Dialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.azp.defog.R;
import com.azp.defog.RunLog;
import com.azp.defog.stamina.CaptureService;
import com.azp.defog.stamina.CloseWatch;
import com.azp.defog.stamina.StaminaActivity;
import com.azp.defog.ui.UiDialog;

/**
 * 游戏关闭后的提醒：问用户「要不要关闭屏幕监测」。判断在 {@link CloseWatch}，这里只管「怎么问」。设计见 docs/游戏关闭提醒.md。
 *
 * 怎么弹：用户这时多半已经回到桌面或别的应用里了，所以不能依赖工具自己的界面。
 *   · 有「显示在其他应用上层」权限（开浮窗就一定有）：直接弹一个悬浮窗对话框，任何界面上面都能看到；
 *   · 没有这个权限，或悬浮窗弹不出来：发一条高重要性通知，点通知回体力助手页，通知上也有「关闭监测」按钮。
 * 同一时刻只留一个提醒；监测停了（不管是谁停的）提醒自动撤掉。
 *
 * 「关闭监测」= 停止取帧服务：释放系统投屏的授权会话 / 停止 Shizuku 截图，通知栏的常驻通知消失。
 * Shizuku、「显示在其他应用上层」这些系统授权本身工具无权撤销，要收回请到 Shizuku / 系统设置里操作。
 *
 * 线程：任意线程可调；窗口和弹窗都投递到主线程。
 */
public final class ClosePrompt {

    private ClosePrompt() { }

    private static final String TAG = "浮窗";
    private static final String PREF = "azp_close_prompt";
    private static final String K_ASK = "ask";
    private static final String CH = "game_closed";
    private static final int NOTI_ID = 4214;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Dialog shown;        // 只在主线程读写

    // ------------------------------------------------------------ 开关（默认开）

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 游戏关闭时要不要提醒；默认要 */
    public static boolean enabled(Context c) { return sp(c).getBoolean(K_ASK, true); }

    public static void setEnabled(Context c, boolean on) { sp(c).edit().putBoolean(K_ASK, on).apply(); }

    // ------------------------------------------------------------ 提醒

    /**
     * @param verdict CLOSED = 查到游戏进程没有了；AWAY = 只知道游戏离开前台很久（不确定关没关）
     * @param awayMs  AWAY 时「很久」是多久（写进文案）
     * @return 有没有真的去弹（开关关了返回 false）
     */
    public static boolean show(Context c, final CloseWatch.Verdict verdict, final long awayMs) {
        final Context app = c.getApplicationContext();
        if (!enabled(app)) return false;
        RunLog.i(TAG, "游戏关闭提醒：" + (verdict == CloseWatch.Verdict.CLOSED ? "进程已没有" : "离开前台超过 " + awayMs / 60000 + " 分钟"));
        MAIN.post(new Runnable() {
            @Override public void run() {
                dismissNow();
                if (OverlayPermission.granted(app)) {
                    try {
                        shown = buildDialog(app, verdict, awayMs, false);
                        return;
                    } catch (Throwable t) {
                        RunLog.i(TAG, "悬浮窗提醒弹不出来，改发通知：" + t);
                        shown = null;
                    }
                }
                notifyFallback(app, verdict, awayMs);
            }
        });
        return true;
    }

    /**
     * 设置页的「预览提醒」：弹出和真实提醒一模一样的对话框，但按钮不真的改任何东西。
     * 没有「显示在其他应用上层」权限就不弹（真实提醒那时会改发通知，预览不模拟通知）。
     * @return false = 没有权限，没弹
     */
    public static boolean preview(Context c, final boolean closed) {
        final Context app = c.getApplicationContext();
        if (!OverlayPermission.granted(app)) return false;
        MAIN.post(new Runnable() {
            @Override public void run() {
                dismissNow();
                try {
                    shown = buildDialog(app, closed ? CloseWatch.Verdict.CLOSED : CloseWatch.Verdict.AWAY, 5L * 60 * 1000, true);
                } catch (Throwable t) {
                    shown = null;
                    toast(app, "预览弹不出来：" + t);
                }
            }
        });
        return true;
    }

    /** 监测停了 / 游戏回来了：撤掉还挂着的提醒（弹窗和通知） */
    public static void cancel(final Context c) {
        final Context app = c.getApplicationContext();
        MAIN.post(new Runnable() {
            @Override public void run() {
                dismissNow();
                try { ((NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NOTI_ID); }
                catch (Throwable ignored) { }
            }
        });
    }

    private static void dismissNow() {
        if (shown != null) {
            try { shown.dismiss(); } catch (Throwable ignored) { }
            shown = null;
        }
    }

    // ------------------------------------------------------------ 文案

    static String title(CloseWatch.Verdict v) {
        return v == CloseWatch.Verdict.CLOSED ? "游戏已关闭" : "游戏好像已经关了";
    }

    static String message(CloseWatch.Verdict v, long awayMs) {
        if (v == CloseWatch.Verdict.CLOSED) {
            return "检测到游戏已经退出，但屏幕监测还开着：它会继续占用屏幕捕获，通知栏里也一直挂着。\n\n"
                    + "要现在关闭监测吗？\n（浮窗已收起，下次进入游戏会自动再出现。）";
        }
        long min = Math.max(1, awayMs / 60000);
        return "游戏离开前台已经超过 " + min + " 分钟，屏幕监测还开着。\n"
                + "工具没法确认游戏进程是否还在，只能按时间判断。\n\n"
                + "要关闭监测吗？游戏其实还开着的话，选「保持开启」即可，这一轮不会再问。";
    }

    // ------------------------------------------------------------ 悬浮窗弹窗

    private static Dialog buildDialog(final Context app, CloseWatch.Verdict v, long awayMs, final boolean preview) {
        return new UiDialog.Builder(app)
                .setSystemOverlay(true)
                .setTitle(title(v))
                .setTone(UiDialog.Tone.WARN)
                .setMessage(message(v, awayMs))
                .setPositiveButton("关闭监测", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        shown = null;
                        if (preview) { toast(app, "（预览）没有真的关闭监测"); return; }
                        CaptureService.stop(app);
                        toast(app, "已关闭屏幕监测");
                    }
                })
                .setNegativeButton("保持开启", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { shown = null; }
                })
                .setNeutralButton("不再提醒", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        shown = null;
                        if (preview) { toast(app, "（预览）没有改动设置"); return; }
                        setEnabled(app, false);
                        toast(app, "以后不再提醒；想恢复：游戏内浮窗 → 设置 → 游戏关闭时提醒");
                    }
                })
                .show();
    }

    // ------------------------------------------------------------ 通知（没有悬浮窗权限时）

    private static void notifyFallback(Context app, CloseWatch.Verdict v, long awayMs) {
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CH, "游戏关闭提醒", NotificationManager.IMPORTANCE_HIGH));
            }
            int pf = Build.VERSION.SDK_INT >= 23
                    ? (PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            Intent open = new Intent(app, StaminaActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent openPi = PendingIntent.getActivity(app, NOTI_ID, open, pf);
            // 「关闭监测」直接发给取帧服务（它本来就处理 stop）：不用打开任何界面
            Intent stop = new Intent(app, CaptureService.class).setAction(CaptureService.ACTION_STOP);
            PendingIntent stopPi = PendingIntent.getService(app, NOTI_ID + 1, stop, pf);

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(app, CH) : new Notification.Builder(app);
            b.setContentTitle(title(v))
                    .setContentText(v == CloseWatch.Verdict.CLOSED ? "屏幕监测还开着，要关闭吗？" : "游戏离开前台很久了，屏幕监测还开着，要关闭吗？")
                    .setStyle(new Notification.BigTextStyle().bigText(message(v, awayMs)))
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setAutoCancel(true)
                    .setContentIntent(openPi)
                    .addAction(0, "关闭监测", stopPi);
            nm.notify(NOTI_ID, b.build());
        } catch (Throwable t) {
            RunLog.i(TAG, "发游戏关闭提醒通知失败：" + t);
        }
    }

    private static void toast(final Context c, final String s) {
        MAIN.post(new Runnable() {
            @Override public void run() { Toast.makeText(c, s, Toast.LENGTH_SHORT).show(); }
        });
    }
}
