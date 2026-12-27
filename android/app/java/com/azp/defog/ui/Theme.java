package com.azp.defog.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Typeface;

/**
 * 设计令牌（颜色 / 字体 / 尺寸）。
 * 与 docs/ui-preview 设计稿里的 CSS 变量一一对应：改配色只改这一个文件。
 * 用法：Activity 创建时调用 {@link #apply(Context)}，之后直接读 Theme.XXX。
 */
public final class Theme {

    private Theme() { }

    public static final int MODE_AUTO = 0, MODE_LIGHT = 1, MODE_DARK = 2;
    private static final String PREF = "azp";
    private static final String KEY_MODE = "themeMode";

    /** 当前是否深色（apply 之后有效） */
    public static boolean dark;

    // 底色与文字
    public static int BG, SURFACE, SURFACE2, STROKE, INK, INK2, INK3;
    // 主色（蔚蓝）与金色（主操作）
    public static int PRIMARY, PRIMARY_D, PRIMARY_S, ON_PRIMARY;
    public static int GOLD, GOLD_HI, GOLD_D, GOLD_S, ON_GOLD;
    // 状态色
    public static int OK, OK_S, WARN, WARN_S, BAD, BAD_S;
    // 其它
    public static int LOGBG, DIM;

    public static final Typeface BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    public static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    public static final Typeface MONO = Typeface.MONOSPACE;

    // ---------------- 模式（跟随系统 / 浅色 / 深色）----------------

    public static int mode(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getInt(KEY_MODE, MODE_AUTO);
    }

    public static void setMode(Context c, int m) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putInt(KEY_MODE, m).apply();
    }

    /** 按用户选择与系统深色状态，装载一套令牌 */
    public static void apply(Context c) {
        int m = mode(c);
        boolean sysDark = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        dark = m == MODE_DARK || (m == MODE_AUTO && sysDark);
        if (dark) {
            BG = 0xFF0A1325; SURFACE = 0xFF13213B; SURFACE2 = 0xFF1B2C4D; STROKE = 0xFF263C63;
            INK = 0xFFEAF1FF; INK2 = 0xFFA9B9D6; INK3 = 0xFF6E83A7;
            PRIMARY = 0xFF5BAAFF; PRIMARY_D = 0xFF8EC4FF; PRIMARY_S = 0xFF1C3560; ON_PRIMARY = 0xFF06142E;
            GOLD = 0xFFFFC95E; GOLD_HI = 0xFFFFDE94; GOLD_D = 0xFFFFD98A; GOLD_S = 0xFF3A2F14; ON_GOLD = 0xFF2E1D00;
            OK = 0xFF38D39B; OK_S = 0xFF123A31; WARN = 0xFFFFB43C; WARN_S = 0xFF40300F;
            BAD = 0xFFFF7479; BAD_S = 0xFF43191D;
            LOGBG = 0xFF0D1830; DIM = 0x9E000000;
        } else {
            BG = 0xFFF2F8FE; SURFACE = 0xFFFFFFFF; SURFACE2 = 0xFFE8F1FB; STROKE = 0xFFD6E4F4;
            INK = 0xFF122640; INK2 = 0xFF566B87; INK3 = 0xFF8A9DB6;
            PRIMARY = 0xFF2A8AEE; PRIMARY_D = 0xFF1A5FC6; PRIMARY_S = 0xFFDCEBFF; ON_PRIMARY = 0xFFFFFFFF;
            GOLD = 0xFFF5B63A; GOLD_HI = 0xFFFFD679; GOLD_D = 0xFF8F5A00; GOLD_S = 0xFFFFF0CC; ON_GOLD = 0xFF3A2500;
            OK = 0xFF11A06E; OK_S = 0xFFDAF5EA; WARN = 0xFFD17E00; WARN_S = 0xFFFFEFD2;
            BAD = 0xFFE3464C; BAD_S = 0xFFFFE3E4;
            LOGBG = 0xFFF5F9FE; DIM = 0x8C071228;
        }
    }

    // ---------------- 尺寸 ----------------

    public static float density() {
        return Resources.getSystem().getDisplayMetrics().density;
    }

    public static int dp(float v) {
        return Math.round(v * density());
    }

    /** 颜色混合：t=0 返回 a，t=1 返回 b */
    public static int mix(int a, int b, float t) {
        int ar = Color.alpha(a), rr = Color.red(a), gr = Color.green(a), br = Color.blue(a);
        int ao = Color.alpha(b), ro = Color.red(b), go = Color.green(b), bo = Color.blue(b);
        return Color.argb(Math.round(ar + (ao - ar) * t), Math.round(rr + (ro - rr) * t),
                Math.round(gr + (go - gr) * t), Math.round(br + (bo - br) * t));
    }

    public static int alpha(int color, float a) {
        return Color.argb(Math.round(255 * a), Color.red(color), Color.green(color), Color.blue(color));
    }
}
