package com.azp.defog.stamina;

import android.content.Context;
import android.os.Build;
import android.os.Environment;

import com.azp.defog.Shell;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 取帧记录：界面上显示最近几条，完整记录写在两个地方——
 *   App 私有目录 files/frame_debug.txt（一定写得进去），
 *   /sdcard/反虚化备份/帧/取帧记录.txt（尽力而为，方便直接发出来）。
 * 1.3G 只留 8 条、每帧都记，一两分钟就把有用的信息冲掉了；这一版：
 *   · 完整保留最近 500 行；
 *   · 连续相同的内容合并成「×N」；
 *   · 成功的取帧最多每 30 秒记一次，出错、状态变化照记。
 */
public final class FrameDebug {

    private static final int KEEP = 500;
    private static final int SHOW = 14;
    private static final long OK_EVERY_MS = 30000;

    private static final Object LOCK = new Object();
    private static final List<String> lines = new ArrayList<String>();
    private static boolean loaded = false;
    private static String lastKey = null;      // 上一条的内容（不含时间），用来合并重复
    private static int lastCount = 0;
    private static String lastBase = null;     // 上一条带时间的原文
    private static long lastOkAt = 0;
    private static boolean lastWasOk = false;

    private FrameDebug() { }

    // ------------------------------------------------------------ 写

    /** 成功。连续成功时最多每 30 秒记一行。 */
    public static void ok(Context c, String route, String detail) {
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            if (lastWasOk && now - lastOkAt < OK_EVERY_MS) return;
            lastOkAt = now;
            lastWasOk = true;
        }
        add(c, route + " 成功 " + detail, false);
    }

    public static void fail(Context c, String route, String why) {
        synchronized (LOCK) { lastWasOk = false; }
        add(c, route + " 失败 " + why, true);
    }

    /** 普通信息（状态变化、心跳、环境） */
    public static void info(Context c, String tag, String text) {
        synchronized (LOCK) { lastWasOk = false; }
        add(c, tag + " · " + text, true);
    }

    /** 服务启动时写一行环境信息：远程排查最需要的就是这些 */
    public static void env(Context c, String route) {
        String ver = "";
        try { ver = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (Throwable ignored) { }
        String screen = "";
        try {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            ((android.view.WindowManager) c.getSystemService(Context.WINDOW_SERVICE))
                    .getDefaultDisplay().getRealMetrics(dm);
            screen = dm.widthPixels + "x" + dm.heightPixels + "@" + dm.densityDpi;
        } catch (Throwable ignored) { }
        info(c, "环境", "工具 v" + ver
                + "；Android " + Build.VERSION.RELEASE + "(API " + Build.VERSION.SDK_INT + ")"
                + "；" + Build.MANUFACTURER + " " + Build.MODEL
                + "；屏幕 " + screen
                + "；Shell=" + Shell.mode + "（" + Shell.detail + "）"
                + "；路线=" + route);
    }

    private static void add(Context c, String text, boolean allowMerge) {
        try {
            Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            synchronized (LOCK) {
                load(app);
                if (allowMerge && text.equals(lastKey) && !lines.isEmpty()) {
                    lastCount++;
                    lines.set(lines.size() - 1, lastBase + " ×" + lastCount);
                } else {
                    lastKey = allowMerge ? text : null;
                    lastCount = 1;
                    lastBase = "[" + time() + "] " + text;
                    lines.add(lastBase);
                    while (lines.size() > KEEP) lines.remove(0);
                }
                flush(app);
            }
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ 读

    /** 界面上显示：最近几行 */
    public static String read(Context c) {
        try {
            Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            synchronized (LOCK) {
                load(app);
                if (lines.isEmpty()) return "（还没有取帧记录）";
                StringBuilder sb = new StringBuilder();
                for (int i = Math.max(0, lines.size() - SHOW); i < lines.size(); i++) {
                    sb.append(lines.get(i)).append("\n");
                }
                return sb.toString().trim();
            }
        } catch (Throwable t) {
            return "（读取取帧记录失败：" + t + "）";
        }
    }

    /** 完整记录（复制 / 发给作者用） */
    public static String readAll(Context c) {
        try {
            Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            synchronized (LOCK) {
                load(app);
                StringBuilder sb = new StringBuilder();
                for (String s : lines) sb.append(s).append("\n");
                return sb.toString();
            }
        } catch (Throwable t) {
            return "";
        }
    }

    public static void clear(Context c) {
        try {
            Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            synchronized (LOCK) {
                lines.clear();
                loaded = true;
                lastKey = null;
                lastCount = 0;
                flush(app);
            }
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ 文件

    private static File privateFile(Context c) {
        return new File(c.getFilesDir(), "frame_debug.txt");
    }

    private static void load(Context c) {
        if (loaded) return;
        loaded = true;
        File f = privateFile(c);
        if (!f.isFile()) return;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String s;
            while ((s = r.readLine()) != null) if (s.length() > 0) lines.add(s);
            r.close();
            while (lines.size() > KEEP) lines.remove(0);
        } catch (Throwable ignored) { }
    }

    private static void flush(Context c) {
        StringBuilder sb = new StringBuilder();
        for (String s : lines) sb.append(s).append("\n");
        byte[] data;
        try { data = sb.toString().getBytes("UTF-8"); } catch (Throwable t) { return; }
        write(privateFile(c), data);
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), FrameStore.PUBLIC_SUB);
            if (dir.exists() || dir.mkdirs()) write(new File(dir, "取帧记录.txt"), data);
        } catch (Throwable ignored) { }
    }

    private static void write(File f, byte[] data) {
        try {
            FileOutputStream out = new FileOutputStream(f);
            out.write(data);
            out.close();
        } catch (Throwable ignored) { }
    }

    private static String time() {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
    }
}
