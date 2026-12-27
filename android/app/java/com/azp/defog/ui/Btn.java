package com.azp.defog.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import static com.azp.defog.ui.Theme.dp;

/**
 * 统一按钮。GOLD = 主操作（打补丁 / 解锁 / 同意），PRIMARY = 主要，TONAL = 次要，
 * OUTLINE = 描边，DANGER = 危险，GHOST = 文字按钮。
 */
public class Btn extends LinearLayout {

    public enum Kind { GOLD, PRIMARY, TONAL, OUTLINE, DANGER, DANGER_SOFT, GHOST }

    private final TextView label;

    public Btn(Context c, Kind kind, CharSequence text, String icon) {
        this(c, kind, text, icon, false);
    }

    public Btn(Context c, Kind kind, CharSequence text, String icon, boolean small) {
        super(c);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER);
        float radius = small ? 12 : 15;
        int fg;
        switch (kind) {
            case GOLD:
                fg = Theme.ON_GOLD;
                GradientDrawable g = Ui.vertical(Theme.GOLD_HI, Theme.GOLD, radius);
                setBackground(g);
                setElevation(Theme.dark ? 0 : dp(2));
                break;
            case PRIMARY:
                fg = Theme.ON_PRIMARY;
                setBackground(Ui.round(Theme.PRIMARY, radius));
                break;
            case TONAL:
                fg = Theme.PRIMARY_D;
                setBackground(Ui.round(Theme.PRIMARY_S, radius));
                break;
            case DANGER:
                fg = Color.WHITE;
                setBackground(Ui.round(Theme.BAD, radius));
                break;
            case DANGER_SOFT:
                fg = Theme.BAD;
                setBackground(Ui.round(Theme.BAD_S, radius));
                break;
            case GHOST:
                fg = Theme.PRIMARY_D;
                setBackground(Ui.round(Color.TRANSPARENT, radius));
                break;
            default:
                fg = Theme.INK;
                setBackground(Ui.round(Color.TRANSPARENT, radius, Theme.STROKE, 1.5f));
        }
        int padH = small ? 14 : 18;
        setPadding(dp(padH), 0, dp(padH), 0);

        if (icon != null) {
            addView(new IconView(c, icon, small ? 16 : 20, fg, 2f), Ui.size(small ? 16 : 20, small ? 16 : 20));
            addView(Ui.space(c, small ? 6 : 8, 1));
        }
        label = Ui.bold(c, text, small ? 13 : 15, fg);
        label.setSingleLine(true);
        addView(label);

        setMinimumHeight(dp(small ? 36 : 48));
        Ui.ripple(this, radius);
        Ui.pressable(this);
    }

    public void setLabel(CharSequence s) {
        label.setText(s);
    }

    @Override
    public void setEnabled(boolean e) {
        super.setEnabled(e);
        setAlpha(e ? 1f : 0.45f);
    }
}
