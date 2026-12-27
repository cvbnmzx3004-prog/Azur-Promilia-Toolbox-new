package com.azp.defog.stamina;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.os.Build;
import android.os.Process;

import com.azp.defog.Shell;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 判断「现在前台是哪个应用」，以及它是不是游戏。
 *
 * 1.3G 及以前用「最近 60 秒 / 10 秒内最后一次 MOVE_TO_FOREGROUND」当前台，那是一个事件窗口而不是状态：
 * 玩家在游戏里待满 10 秒就判成「游戏不在前台」，待满 60 秒连「工具自己在不在前台」都判不出。
 * 这一版改成两条互相补位的路：
 *   1) Shizuku / root 可用时，直接问系统当前的焦点应用（dumpsys window），这是真正的「状态」；
 *   2) 否则用「使用情况访问」的事件流做状态机：按顺序处理 恢复 / 暂停 / 息屏 事件，一直保持「当前前台」。
 * 工具自己在不在前台，不在这里判断，用 App.uiVisible()（界面生命周期，不要任何权限）。
 */
public final class GameWatch {

    public static final String[] PKGS = {
            "com.manjuu.promilia",
            "com.manjuu.promilia.bilibili",
            "com.jimi.azurpromilia",
            "com.Yostar.AzurpromiliaJP"
    };

    public static final String SRC_SHELL = "shell";
    public static final String SRC_USAGE = "usage";
    public static final String SRC_NONE = "none";

    private GameWatch() { }

    // ------------------------------------------------------------ 权限

    public static boolean hasUsageAccess(Context c) {
        try {
            AppOpsManager aom = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            int mode;
            if (Build.VERSION.SDK_INT >= 29) {
                mode = aom.unsafeCheckOpNoThrow("android:get_usage_stats",
                        Process.myUid(), c.getPackageName());
            } else {
                mode = aom.checkOpNoThrow("android:get_usage_stats",
                        Process.myUid(), c.getPackageName());
            }
            if (mode == AppOpsManager.MODE_ALLOWED) return true;
            // 某些 ROM 的 AppOps 名称不一致，实际能查就说明有权限
            UsageStatsManager usm = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            UsageEvents ev = usm.queryEvents(now - 60000, now);
            return ev != null && ev.hasNextEvent();
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------ 对外：刷新 / 缓存

    private static volatile String cachedPkg = null;
    private static volatile String cachedSrc = SRC_NONE;
    private static volatile String lastShellNote = "";

    /**
     * 重新判断一次前台应用并缓存结果。会执行 shell，必须在后台线程调用。
     * @param tryShell Shizuku / root 可用时是否优先问系统（true 时 shell 取不到才退回使用记录）
     * @return 前台应用包名；取不到返回 null
     */
    public static String refresh(Context c, boolean tryShell) {
        String pkg = null;
        String src = SRC_NONE;
        if (tryShell && shellReady()) {
            String s = foregroundViaShell();
            if (s != null) { pkg = s; src = SRC_SHELL; }
        }
        if (pkg == null) {
            String u = foregroundViaUsage(c);
            if (u != null) { pkg = u; src = SRC_USAGE; }
        }
        cachedPkg = pkg;
        cachedSrc = src;
        return pkg;
    }

    /** 最近一次 refresh 的结果（廉价，可在任意线程读） */
    public static String cachedPackage() { return cachedPkg; }

    public static String cachedSource() { return cachedSrc; }

    /** shell 路上最近一次取到的原始行（取不到时写进记录，方便对照真机输出） */
    public static String shellNote() { return lastShellNote; }

    public static boolean isGame(String pkg) {
        if (pkg == null) return false;
        for (String p : PKGS) if (p.equals(pkg)) return true;
        return false;
    }

    public static boolean shellReady() {
        return Shell.mode == Shell.Mode.SHIZUKU || Shell.mode == Shell.Mode.ROOT;
    }

    /**
     * 游戏主进程还在不在：{@link ProcProbe#ALIVE} / {@link ProcProbe#DEAD} / {@link ProcProbe#UNKNOWN}。
     * 只有 Shizuku / root 能看到别的应用的进程；没有它们、或命令执行失败都返回 UNKNOWN（不是「没有」）。
     * 会执行 shell，必须在后台线程调用。解析规则和可信度见 {@link ProcProbe}。
     */
    public static int processState(Context c) {
        if (!shellReady()) return ProcProbe.UNKNOWN;
        try {
            return ProcProbe.parse(runLines(ProcProbe.COMMAND), c.getPackageName(), PKGS);
        } catch (Throwable t) {
            return ProcProbe.UNKNOWN;
        }
    }

    // ------------------------------------------------------------ 路 1：问系统（Shizuku / root）

    // 例：mCurrentFocus=Window{3c1a2f u0 com.manjuu.promilia/com.unity3d.player.UnityPlayerActivity}
    //     mFocusedApp=ActivityRecord{9b1 u0 com.manjuu.promilia/.MainActivity t123}
    //     topResumedActivity=ActivityRecord{... u0 com.manjuu.promilia/.MainActivity t123}
    private static final Pattern PKG_IN_LINE = Pattern.compile("\\bu\\d+\\s+([A-Za-z0-9_.]+)/");

    private static String foregroundViaShell() {
        try {
            // 先看「焦点应用」，其次「焦点窗口」。下拉通知栏 / 输入法等窗口没有「包名/类名」，会自动被跳过。
            String a = runLines("dumpsys window 2>/dev/null | grep -E 'mFocusedApp|mCurrentFocus|mFocusedWindow'");
            String pkg = pickPackage(a, "mFocusedApp");
            if (pkg == null) pkg = pickPackage(a, "mCurrentFocus");
            if (pkg == null) pkg = pickPackage(a, "mFocusedWindow");
            if (pkg != null) { lastShellNote = ""; return pkg; }
            // 兜底：问 activity 管理器的「顶部已恢复的 Activity」
            String b = runLines("dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|ResumedActivity'");
            pkg = pickPackage(b, "ResumedActivity");
            if (pkg != null) { lastShellNote = ""; return pkg; }
            lastShellNote = "dumpsys 没解出包名：window=" + clip(a) + " | activity=" + clip(b);
            return null;
        } catch (Throwable t) {
            lastShellNote = "dumpsys 执行失败：" + t;
            return null;
        }
    }

    private static String runLines(String cmd) throws Exception {
        Shell.Bin r = Shell.execBinary(cmd);
        return r.out == null ? "" : new String(r.out, "UTF-8");
    }

    private static String pickPackage(String text, String key) {
        if (text == null) return null;
        for (String line : text.split("\n")) {
            if (!line.contains(key)) continue;
            Matcher m = PKG_IN_LINE.matcher(line);
            if (m.find()) return m.group(1);
        }
        return null;
    }

    private static String clip(String s) {
        if (s == null) return "";
        s = s.trim().replace("\n", " ⏎ ");
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    // ------------------------------------------------------------ 路 2：使用情况事件流状态机

    // UsageEvents.Event 的类型值（用整数，避免随 compileSdk 变化时被标成过时 / 不存在）
    private static final int EV_RESUMED = 1;        // ACTIVITY_RESUMED（旧名 MOVE_TO_FOREGROUND）
    private static final int EV_PAUSED = 2;         // ACTIVITY_PAUSED（旧名 MOVE_TO_BACKGROUND）
    private static final int EV_SCREEN_OFF = 16;    // SCREEN_NON_INTERACTIVE
    private static final int EV_KEYGUARD_ON = 17;   // KEYGUARD_SHOWN

    private static final Object LOCK = new Object();
    private static String usagePkg = null;      // 状态机算出的当前前台；null = 没有 / 未知（息屏、切换瞬间）
    private static String usageCls = null;
    private static long usageCursor = 0;        // 已处理到的事件时间
    private static boolean usageInit = false;

    private static String foregroundViaUsage(Context c) {
        try {
            UsageStatsManager usm = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return null;
            long now = System.currentTimeMillis();
            synchronized (LOCK) {
                // 第一次回看 6 小时，把「当前状态」推出来；之后只处理新事件
                long from = usageInit ? usageCursor : now - 6L * 3600L * 1000L;
                if (from > now) from = now - 1000;                      // 手机时间被往回调过
                UsageEvents ev = usm.queryEvents(from, now + 1000);
                if (ev == null) return usagePkg;
                UsageEvents.Event e = new UsageEvents.Event();
                while (ev.hasNextEvent()) {
                    ev.getNextEvent(e);
                    long ts = e.getTimeStamp();
                    if (usageInit && ts < usageCursor) continue;        // 已经处理过的旧事件
                    if (ts > usageCursor) usageCursor = ts;
                    apply(e.getEventType(), e.getPackageName(), e.getClassName());
                }
                if (!usageInit) {
                    usageInit = true;
                    if (usageCursor < now - 2000) usageCursor = now - 2000;
                }
                return usagePkg;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static void apply(int type, String pkg, String cls) {
        switch (type) {
            case EV_RESUMED:
                usagePkg = pkg;
                usageCls = cls;
                break;
            case EV_PAUSED:
                // 只有「当前这个 Activity 自己」暂停才清空；同包别的 Activity 先后顺序乱了也不影响
                if (pkg != null && pkg.equals(usagePkg) && (cls == null || cls.equals(usageCls))) {
                    usagePkg = null;
                    usageCls = null;
                }
                break;
            case EV_SCREEN_OFF:
            case EV_KEYGUARD_ON:
                usagePkg = null;
                usageCls = null;
                break;
            default:
                break;
        }
    }
}
