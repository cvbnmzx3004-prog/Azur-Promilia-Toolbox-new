package com.azp.defog.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import static com.azp.defog.ui.Theme.dp;

/** 界面小工具：圆角底、涟漪、文字、标签、卡片、分节标题。所有尺寸单位都是 dp。 */
public final class Ui {

    private Ui() { }

    /** 语义色调（标签 / 图标块 / 提示条共用） */
    public enum Tone { NEUTRAL, PRIMARY, OK, WARN, BAD, GOLD, GLASS }

    public static int fg(Tone t) {
        switch (t) {
            case PRIMARY: return Theme.PRIMARY_D;
            case OK: return Theme.OK;
            case WARN: return Theme.WARN;
            case BAD: return Theme.BAD;
            case GOLD: return Theme.GOLD_D;
            case GLASS: return Color.WHITE;
            default: return Theme.INK2;
        }
    }

    public static int bg(Tone t) {
        switch (t) {
            case PRIMARY: return Theme.PRIMARY_S;
            case OK: return Theme.OK_S;
            case WARN: return Theme.WARN_S;
            case BAD: return Theme.BAD_S;
            case GOLD: return Theme.GOLD_S;
            case GLASS: return 0x33FFFFFF;
            default: return Theme.SURFACE2;
        }
    }

    // ---------------- 背景 ----------------

    public static GradientDrawable round(int fill, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    public static GradientDrawable round(int fill, float radiusDp, int stroke, float strokeDp) {
        GradientDrawable g = round(fill, radiusDp);
        g.setStroke(Math.max(1, dp(strokeDp)), stroke);
        return g;
    }

    public static GradientDrawable dashed(int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.TRANSPARENT);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(dp(1.5f), stroke, dp(5), dp(4));
        return g;
    }

    public static GradientDrawable vertical(int top, int bottom, float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    /** 卡片底：圆角 + 描边 + 轻阴影（深色模式没有阴影，靠描边分层） */
    public static void card(View v, float radiusDp) {
        v.setBackground(round(Theme.SURFACE, radiusDp, Theme.STROKE, 1));
        v.setElevation(Theme.dark ? 0 : dp(2));
    }

    /** 把视图按圆角裁切（图片 / 渐变子视图不会溢出圆角） */
    public static void clipRound(View v, final float radiusDp) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(radiusDp));
            }
        });
        v.setClipToOutline(true);
    }

    /** 点按涟漪（前景层），与圆角一致 */
    public static void ripple(View v, float radiusDp) {
        int c = Theme.dark ? 0x33FFFFFF : 0x22000000;
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(radiusDp));
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(c), null, mask));
        v.setClickable(true);
    }

    /** 按下时轻微缩放 */
    public static void pressable(View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    view.animate().scaleX(0.975f).scaleY(0.975f).setDuration(90).start();
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    view.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                }
                return false;
            }
        });
    }

    // ---------------- 文字 ----------------

    public static TextView text(Context c, CharSequence s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setLineSpacing(dp(2), 1f);
        return t;
    }

    public static TextView bold(Context c, CharSequence s, float sp, int color) {
        TextView t = text(c, s, sp, color);
        t.setTypeface(Theme.BOLD);
        return t;
    }

    public static TextView medium(Context c, CharSequence s, float sp, int color) {
        TextView t = text(c, s, sp, color);
        t.setTypeface(Theme.MEDIUM);
        return t;
    }

    public static TextView oneLine(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    // ---------------- 布局参数 ----------------

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    /** 宽撑满、高包裹，四个外边距（dp） */
    public static LinearLayout.LayoutParams row(float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    public static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    public static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams size(float wDp, float hDp) {
        return new LinearLayout.LayoutParams(dp(wDp), dp(hDp));
    }

    public static View space(Context c, float wDp, float hDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(wDp), dp(hDp)));
        return v;
    }

    public static LinearLayout vbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout hbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    // ---------------- 复合小件 ----------------

    /** 圆角图标块（状态图标、功能图标） */
    public static FrameLayout tile(Context c, String icon, Tone tone, float sizeDp, float iconDp) {
        FrameLayout f = new FrameLayout(c);
        f.setBackground(tone == Tone.GLASS
                ? round(0x33FFFFFF, sizeDp * 0.32f, 0x4DFFFFFF, 1)
                : round(bg(tone), sizeDp * 0.32f));
        IconView iv = new IconView(c, icon, iconDp, fg(tone));
        f.addView(iv, new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return f;
    }

    /** 小标签（pill） */
    public static View pill(Context c, CharSequence s, Tone tone, String icon) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setBackground(tone == Tone.GLASS
                ? round(0x33FFFFFF, 11, 0x47FFFFFF, 1)
                : round(bg(tone), 11));
        l.setPadding(dp(9), 0, dp(9), 0);
        if (icon != null) {
            l.addView(new IconView(c, icon, 12, fg(tone), 2.2f), size(12, 12));
            l.addView(space(c, 4, 1));
        }
        TextView t = text(c, s, 11, fg(tone));
        t.setTypeface(Theme.BOLD);
        l.addView(t);
        l.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(22)));
        return l;
    }

    public static View pill(Context c, CharSequence s, Tone tone) {
        return pill(c, s, tone, null);
    }

    /** 分节标题：✦ 标题 …… 右侧小字 */
    public static LinearLayout section(Context c, CharSequence title, CharSequence right) {
        LinearLayout l = hbox(c);
        l.setPadding(dp(2), 0, dp(2), 0);
        l.addView(new IconView(c, "sparkle", 14, Theme.GOLD), size(14, 14));
        l.addView(space(c, 8, 1));
        TextView t = bold(c, title, 15, Theme.INK);
        l.addView(t, weight(1));
        if (right != null) l.addView(text(c, right, 12, Theme.INK3));
        l.setLayoutParams(row(0, 22, 0, 10));
        return l;
    }

    /** 提示条：带图标的色块，用来放警告 / 说明 */
    public static LinearLayout note(Context c, String icon, Tone tone, CharSequence msg) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.TOP);
        l.setBackground(round(bg(tone), 15));
        l.setPadding(dp(13), dp(11), dp(13), dp(11));
        IconView iv = new IconView(c, icon, 18, fg(tone));
        LinearLayout.LayoutParams ip = size(18, 18);
        ip.topMargin = dp(1);
        l.addView(iv, ip);
        l.addView(space(c, 10, 1));
        TextView t = text(c, msg, 12.5f, Theme.INK2);
        t.setLineSpacing(dp(3), 1f);
        l.addView(t, weight(1));
        return l;
    }

    /** 淡入上移（页面进入时让卡片依次出现） */
    public static void enter(View v, int index) {
        v.setAlpha(0f);
        v.setTranslationY(dp(14));
        v.animate().alpha(1f).translationY(0).setStartDelay(Math.min(index, 8) * 45L)
                .setDuration(320).start();
    }
}
