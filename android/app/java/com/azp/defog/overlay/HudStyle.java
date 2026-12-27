package com.azp.defog.overlay;

import android.graphics.Color;

/** 浮窗用的颜色。和工具深色主题（ui/Theme）同一套令牌：游戏里永远用深色，不跟系统深浅色走。 */
final class HudStyle {

    private HudStyle() { }

    static final int BG = 0xFF0A1325;          // Theme.BG 深色
    static final int STROKE = 0xFF263C63;
    static final int INK = 0xFFEAF1FF;
    static final int INK2 = 0xFFA9B9D6;
    static final int INK3 = 0xFF6E83A7;
    static final int GOLD = 0xFFFFC95E;
    static final int PRIMARY = 0xFF5BAAFF;
    static final int OK = 0xFF38D39B;
    static final int WARN = 0xFFFFB43C;

    static final int PANEL_BG = withAlpha(BG, 0.80f);
    static final int BTN_BG = withAlpha(BG, 0.72f);
    static final int BTN_ON = withAlpha(GOLD, 0.92f);
    static final int TRACK = Color.argb(36, 255, 255, 255);
    static final int SEP = Color.argb(31, 255, 255, 255);

    static int withAlpha(int rgb, float a) {
        return (rgb & 0x00FFFFFF) | ((int) (a * 255) << 24);
    }

    static int dotColor(int dot) {
        return dot == HudData.DOT_FRESH ? OK : dot == HudData.DOT_ESTIMATE ? WARN : INK3;
    }
}
