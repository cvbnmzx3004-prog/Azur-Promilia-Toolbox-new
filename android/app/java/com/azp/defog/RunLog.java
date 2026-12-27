package com.azp.defog;

import android.content.Context;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 运行日志：写在 /sdcard/反虚化备份/运行日志.txt，出问题时让用户发这个文件。 */
public final class RunLog {

    private static final Object LOCK = new Object();
    private static File file;
    private static boolean inited = false;

    private RunLog() { }

    private static File fallback;

    /** 指定备用目录（/sdcard 不可写时用） */
    public static void setFallbackDir(File dir) {
        fallback = dir;
        if (dir != null && file != null) {
            // 已经确定过路径就不再改
        }
    }

    public static File file() {
        if (file == null) {
            File dir = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/反虚化备份");
            dir.mkdirs();
            File f = new File(dir, "运行日志.txt");
            // 试写一次，失败就换 App 私有目录
            try {
                java.io.FileOutputStream fo = new java.io.FileOutputStream(f, true);
                fo.write(new byte[0]);
                fo.close();
                file = f;
            } catch (Throwable e) {
                if (fallback == null) {
                    fallback = new File(Environment.getExternalStorageDirectory(),
                            "Android/data/com.azp.defog/files/logs");
                }
                fallback.mkdirs();
                file = new File(fallback, "运行日志.txt");
            }
        }
        return file;
    }

    private static String ts() {
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
    }

    /** 每次进程启动写一段环境信息，方便排查 */
    public static void init(Context ctx) {
        if (inited) return;
        inited = true;
        rotateIfNeeded();
        StringBuilder sb = new StringBuilder();
        sb.append("\n================ 新会话 ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append(" ================\n");
        sb.append("机型: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        sb.append("系统: Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            sb.append("工具版本: ").append(pi.versionName).append(" (").append(pi.versionCode).append(")\n");
        } catch (Throwable ignored) { }
        Shell.detect();
        sb.append("提权: ").append(Shell.detail).append("\n");
        append(sb.toString());
    }

    public static void i(String tag, String msg) {
        append(ts() + " [" + tag + "] " + msg + "\n");
    }

    /**
     * 启动时整理日志：
     * 跨天或超过 2MB 就把 运行日志.txt 归档成 日志/运行日志-YYYY-MM-DD.txt，
     * 然后删掉 7 天前的归档。
     */
    public static void rotateIfNeeded() {
        try {
            File f = file();
            if (!f.isFile()) return;
            String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
            String last = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(f.lastModified()));
            boolean crossDay = !last.startsWith(today);
            if (!crossDay && f.length() < 2 * 1024 * 1024) return;

            File dir = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/反虚化备份/日志");
            dir.mkdirs();
            String day = last.substring(0, 10);
            File arc = new File(dir, "运行日志-" + day + ".txt");
            if (arc.exists()) arc.delete();
            if (f.renameTo(arc)) {
                // 成功
            } else {
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                java.io.FileOutputStream out = new java.io.FileOutputStream(arc);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                in.close();
                out.close();
                f.delete();
            }
            pruneArchives(dir, 7);
        } catch (Throwable ignored) { }
    }

    /** 只保留最近 days 天 */
    public static void pruneArchives(File dir, int days) {
        try {
            File[] fs = dir.listFiles();
            if (fs == null) return;
            long limit = System.currentTimeMillis() - days * 24L * 3600L * 1000L;
            for (File f : fs) {
                if (f.isFile() && f.getName().startsWith("运行日志-") && f.lastModified() < limit) f.delete();
            }
        } catch (Throwable ignored) { }
    }

    private static void append(String s) {
        synchronized (LOCK) {
            try {
                FileOutputStream out = new FileOutputStream(file(), true);
                out.write(s.getBytes("UTF-8"));
                out.close();
            } catch (Throwable ignored) { }
        }
    }

    public static String readAll() {
        try {
            File f = file();
            if (!f.isFile()) return "(还没有日志)";
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            in.close();
            String s = new String(b, 0, off, "UTF-8");
            if (s.length() > 60000) s = s.substring(s.length() - 60000);
            return s;
        } catch (Throwable t) {
            return "(读取失败: " + t + ")";
        }
    }

    public static void clear() {
        try { file().delete(); } catch (Throwable ignored) { }
    }
}