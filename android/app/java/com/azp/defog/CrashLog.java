package com.azp.defog;

import android.content.Context;
import android.os.Environment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 把崩溃写到 /sdcard/反虚化备份/crash.txt，方便用户直接发回来。 */
public final class CrashLog {
    private CrashLog() { }

    public static File file() {
        File dir = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/反虚化备份");
        dir.mkdirs();
        return new File(dir, "crash.txt");
    }

    public static void write(Context ctx, String tag, Throwable t) {
        try {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            pw.println("==== " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + tag);
            if (t != null) t.printStackTrace(pw);
            pw.println();
            FileOutputStream out = new FileOutputStream(file(), true);
            out.write(sw.toString().getBytes("UTF-8"));
            out.close();
        } catch (Throwable ignored) { }
    }

    public static void install() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread th, Throwable t) {
                write(null, "uncaught/" + th.getName(), t);
                if (prev != null) prev.uncaughtException(th, t);
            }
        });
    }
}
