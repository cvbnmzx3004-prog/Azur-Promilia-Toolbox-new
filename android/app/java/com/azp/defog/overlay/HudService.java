package com.azp.defog.overlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;

import com.azp.defog.App;
import com.azp.defog.HomeActivity;
import com.azp.defog.R;
import com.azp.defog.RunLog;
import com.azp.defog.Shell;
import com.azp.defog.stamina.CaptureService;
import com.azp.defog.stamina.GameWatch;

/**
 * 游戏内浮窗的后台服务：浮窗开着、屏幕识别监视（CaptureService）没开时，由它来回答浮窗唯一需要的问题——游戏在不在前台。
 *
 * 为什么要有它：1.3.0016 的浮窗只能靠监视服务（CaptureService）驱动，没开监视就看不到浮窗；
 * 现在浮窗有了自己的开关（主界面），也要能单独用（后面互动地图的小地图页也用它），所以不能再绑着监视。
 *
 * 分工：
 *   · 监视在跑：CaptureService 每 2 秒告诉浮窗一次，这里什么都不问，只保持活着；
 *   · 监视没跑：这里问游戏在不在前台（Shizuku / root 问系统，否则用「使用情况访问」），再告诉浮窗；
 *     不取帧、不识别，也不读游戏数据。
 * 前台判断（Shizuku 路线要执行 dumpsys window）不便宜，所以：游戏在前台每 4 秒一次（浮窗离开游戏最多多留 4 秒），
 * 不在游戏里每 5 秒一次，息屏时每 30 秒才看一眼，工具自己的界面在前台时不问。
 *
 * 服务是前台服务（通知栏有一条低重要性通知，点它回到主界面）。重启手机后不会自启：要打开一次工具它才会重新起来。
 */
public final class HudService extends Service {

    private static final String TAG = "浮窗";
    private static final int NOTI_ID = 4212;
    private static final String CH = "hud";
    private static final long GAME_MS = 4000, IDLE_MS = 5000, SCREEN_OFF_MS = 30000, DETECT_MS = 30000;

    private static volatile boolean alive;

    private HandlerThread thread;
    private Handler bg;
    private volatile boolean destroyed;
    private long lastDetect;

    /**
     * 按当前设置让服务和浮窗保持一致：开关开着并且有权限就确保服务在跑，否则让服务退出、浮窗收起。
     * 可以重复调用（打开界面、改开关、授权完成之后都调一次）；任意线程，不阻塞。
     */
    public static void sync(Context c) {
        Context app = c.getApplicationContext();
        boolean want = HudPrefs.enabled(app) && OverlayPermission.granted(app);
        if (want) {
            if (alive) return;
            try {
                Intent i = new Intent(app, HudService.class);
                if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i); else app.startService(i);
            } catch (Throwable t) {
                RunLog.i(TAG, "启动浮窗服务失败：" + t);
            }
        } else {
            try { app.stopService(new Intent(app, HudService.class)); } catch (Throwable ignored) { }
            FloatHud.poke(app);       // 开关关了 / 权限没了：让浮窗按最新设置收起
        }
    }

    /** 服务现在是不是活着 */
    public static boolean running() { return alive; }

    // ------------------------------------------------------------ 生命周期

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        alive = true;
        destroyed = false;
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        startForeground(NOTI_ID, buildNotification());
        if (thread == null) {
            thread = new HandlerThread("hudsvc");
            thread.start();
            bg = new Handler(thread.getLooper());
            RunLog.i(TAG, "浮窗服务启动");
        }
        bg.removeCallbacks(poll);
        bg.post(poll);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        destroyed = true;
        alive = false;
        if (bg != null) bg.removeCallbacksAndMessages(null);
        if (thread != null) thread.quitSafely();
        // 监视还在跑就由它继续驱动浮窗；否则开关关了浮窗要收起（FloatHud 自己按开关判断）
        FloatHud.poke(this);
        RunLog.i(TAG, "浮窗服务停止");
        super.onDestroy();
    }

    // ------------------------------------------------------------ 轮询（后台线程）

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            long delay = IDLE_MS;
            try {
                delay = pollOnce();
            } catch (Throwable t) {
                RunLog.i(TAG, "浮窗服务轮询失败：" + t);
            }
            if (!destroyed) bg.postDelayed(this, delay);
        }
    };

    private long pollOnce() {
        long now = System.currentTimeMillis();
        if (!HudPrefs.enabled(this) || !OverlayPermission.granted(this)) {
            stopSelf();                                   // 开关关了 / 权限被收回：服务没有存在的理由了
            return IDLE_MS;
        }
        if (CaptureService.running(this)) return IDLE_MS;   // 监视在跑：它负责告诉浮窗

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean screenOn = pm == null || pm.isInteractive();
        if (!screenOn) {
            FloatHud.update(this, false, false, false);
            return SCREEN_OFF_MS;
        }
        if (App.uiVisible()) {                            // 工具自己在前台：浮窗不出现（预览除外，预览走另一条路）
            FloatHud.update(this, false, false, false);
            return IDLE_MS;
        }
        if (!GameWatch.shellReady() && now - lastDetect > DETECT_MS) {
            lastDetect = now;
            Shell.detect();                               // 用户可能刚在 Shizuku 里点了允许；会执行 shell，所以放在后台线程
        }
        String fg = GameWatch.refresh(this, GameWatch.shellReady());
        boolean game = GameWatch.isGame(fg);
        FloatHud.update(this, game, false, false);
        return game ? GAME_MS : IDLE_MS;
    }

    // ------------------------------------------------------------ 通知

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CH, "游戏内浮窗", NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, HomeActivity.class);
        int pf = Build.VERSION.SDK_INT >= 23
                ? (PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, pf);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        b.setContentTitle("游戏内浮窗").setContentText("待命 · 游戏在前台时显示原初之流")
                .setSmallIcon(R.mipmap.ic_launcher).setOngoing(true).setContentIntent(pi);
        return b.build();
    }
}
