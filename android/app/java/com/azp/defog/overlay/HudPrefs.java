package com.azp.defog.overlay;

import android.content.Context;
import android.content.SharedPreferences;

/** 浮窗的设置：开关、尺寸档、位置、自动收起。位置存的是「在可拖动范围里的比例」，不是像素。 */
public final class HudPrefs {

    private HudPrefs() { }

    private static final String PREF = "azp_hud";
    private static final String K_ON = "on", K_SCALE = "scale", K_POS = "pos", K_AUTO = "auto_sec", K_NOTICED = "noticed", K_ASKED = "asked_on_start";

    /** 自动收起的秒数选项；0 = 不自动收起 */
    public static final int[] AUTO_SECS = {5, 8, 15, 0};
    public static final String[] AUTO_NAMES = {"5 秒", "8 秒", "15 秒", "不收起"};

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 默认关闭：首次开启要先看一次说明 */
    public static boolean enabled(Context c) { return sp(c).getBoolean(K_ON, false); }

    public static void setEnabled(Context c, boolean on) { sp(c).edit().putBoolean(K_ON, on).apply(); }

    public static int scaleIdx(Context c) {
        int i = sp(c).getInt(K_SCALE, 0);
        return Math.max(0, Math.min(HudGeometry.SCALES.length - 1, i));
    }

    public static void setScaleIdx(Context c, int i) { sp(c).edit().putInt(K_SCALE, i).apply(); }

    /** 位置比例 0..1；没设过返回 -1（用默认位置） */
    public static float pos(Context c) { return sp(c).getFloat(K_POS, -1f); }

    public static void setPos(Context c, float t) { sp(c).edit().putFloat(K_POS, t).apply(); }

    public static void resetPos(Context c) { sp(c).edit().remove(K_POS).apply(); }

    public static int autoIdx(Context c) {
        int i = sp(c).getInt(K_AUTO, 1);
        return Math.max(0, Math.min(AUTO_SECS.length - 1, i));
    }

    public static void setAutoIdx(Context c, int i) { sp(c).edit().putInt(K_AUTO, i).apply(); }

    public static int autoSeconds(Context c) { return AUTO_SECS[autoIdx(c)]; }

    public static boolean noticed(Context c) { return sp(c).getBoolean(K_NOTICED, false); }

    public static void setNoticed(Context c) { sp(c).edit().putBoolean(K_NOTICED, true).apply(); }

    /** 点「开始监测」时问过「要不要同时开浮窗」没有（问一次就够，选了「先不用」不再打扰） */
    public static boolean askedOnStart(Context c) { return sp(c).getBoolean(K_ASKED, false); }

    public static void setAskedOnStart(Context c) { sp(c).edit().putBoolean(K_ASKED, true).apply(); }
}
