package com.azp.defog.ui;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static com.azp.defog.ui.Theme.dp;

/**
 * 统一风格的弹窗，用法与 AlertDialog.Builder 一致（setTitle / setMessage / setPositiveButton ...），
 * 所以业务代码只需把 `new AlertDialog.Builder(ctx)` 换成 `new UiDialog.Builder(ctx)`。
 * 额外：setTone 决定图标与主按钮颜色（INFO / WARN / DANGER）。
 */
public final class UiDialog {

    private UiDialog() { }

    public enum Tone { INFO, WARN, DANGER }

    public static final class Builder {
        private final Context ctx;
        private CharSequence title, message;
        private CharSequence pos, neg, neu;
        private DialogInterface.OnClickListener posL, negL, neuL;
        private boolean cancelable = true;
        private View custom;
        private Tone tone = Tone.INFO;
        private String icon;
        private boolean overlay;

        public Builder(Context c) { this.ctx = c; }

        /**
         * 作为系统悬浮窗显示：不需要 Activity，在桌面、别的应用上面也能弹出来（要「显示在其他应用上层」权限，主线程调用）。
         * 游戏关闭提醒用它：那时用户多半已经不在工具里了。
         */
        public Builder setSystemOverlay(boolean b) { overlay = b; return this; }

        public Builder setTitle(CharSequence t) { title = t; return this; }
        public Builder setMessage(CharSequence m) { message = m; return this; }
        public Builder setView(View v) { custom = v; return this; }
        public Builder setCancelable(boolean b) { cancelable = b; return this; }
        public Builder setTone(Tone t) { tone = t; return this; }
        public Builder setIcon(String name) { icon = name; return this; }

        public Builder setPositiveButton(CharSequence t, DialogInterface.OnClickListener l) { pos = t; posL = l; return this; }
        public Builder setNegativeButton(CharSequence t, DialogInterface.OnClickListener l) { neg = t; negL = l; return this; }
        public Builder setNeutralButton(CharSequence t, DialogInterface.OnClickListener l) { neu = t; neuL = l; return this; }

        public Dialog show() {
            final Dialog d = new Dialog(ctx);
            d.requestWindowFeature(Window.FEATURE_NO_TITLE);
            d.setCancelable(cancelable);
            d.setCanceledOnTouchOutside(cancelable);

            LinearLayout card = Ui.vbox(ctx);
            card.setBackground(Ui.round(Theme.SURFACE, 26, Theme.STROKE, 1));
            card.setPadding(dp(20), dp(22), dp(20), dp(18));

            // 图标块
            int fg, bg;
            String ic;
            switch (tone) {
                case WARN: fg = Theme.WARN; bg = Theme.WARN_S; ic = "warn"; break;
                case DANGER: fg = Theme.BAD; bg = Theme.BAD_S; ic = "trash"; break;
                default: fg = Theme.PRIMARY_D; bg = Theme.PRIMARY_S; ic = "sparkle";
            }
            if (icon != null) ic = icon;
            FrameLayout tile = new FrameLayout(ctx);
            tile.setBackground(Ui.round(bg, 16));
            tile.addView(new IconView(ctx, ic, 26, fg), new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
            card.addView(tile, Ui.size(46, 46));

            if (title != null) {
                TextView t = Ui.bold(ctx, title, 18, Theme.INK);
                card.addView(t, Ui.row(0, 12, 0, 0));
            }
            if (message != null) {
                TextView m = Ui.text(ctx, message, 13.5f, Theme.INK2);
                m.setLineSpacing(dp(4), 1f);
                MaxHeightScroll sc = new MaxHeightScroll(ctx, 0.5f);
                sc.setVerticalScrollBarEnabled(false);
                sc.addView(m);
                card.addView(sc, Ui.row(0, 8, 0, 0));
            }
            if (custom != null) {
                if (custom.getParent() instanceof ViewGroup) ((ViewGroup) custom.getParent()).removeView(custom);
                card.addView(custom, Ui.row(0, 10, 0, 0));
            }

            // 按钮：两个并排，三个或有「中性」按钮时竖排
            boolean stack = neu != null || (pos != null && neg != null && (pos.length() + neg.length()) > 12);
            LinearLayout bar = new LinearLayout(ctx);
            bar.setOrientation(stack ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            Btn pb = null, nb = null, ub = null;
            if (neg != null) nb = make(d, new Btn(ctx, Btn.Kind.OUTLINE, neg, null), negL, DialogInterface.BUTTON_NEGATIVE);
            if (pos != null) {
                Btn.Kind k = tone == Tone.DANGER ? Btn.Kind.DANGER : Btn.Kind.GOLD;
                pb = make(d, new Btn(ctx, k, pos, null), posL, DialogInterface.BUTTON_POSITIVE);
            }
            if (neu != null) ub = make(d, new Btn(ctx, Btn.Kind.GHOST, neu, null), neuL, DialogInterface.BUTTON_NEUTRAL);

            if (stack) {
                if (pb != null) bar.addView(pb, Ui.row(0, 0, 0, 8));
                if (nb != null) bar.addView(nb, Ui.row(0, 0, 0, 8));
                if (ub != null) bar.addView(ub, Ui.row(0, 0, 0, 0));
            } else {
                if (nb != null) bar.addView(nb, new LinearLayout.LayoutParams(0, dp(48), 1f));
                if (nb != null && pb != null) bar.addView(Ui.space(ctx, 10, 1));
                if (pb != null) bar.addView(pb, new LinearLayout.LayoutParams(0, dp(48), 1f));
            }
            if (bar.getChildCount() > 0) card.addView(bar, Ui.row(0, 18, 0, 0));

            d.setContentView(card);
            Window w = d.getWindow();
            if (overlay && w != null) {
                w.setType(Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE);
            }
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.setDimAmount(Theme.dark ? 0.62f : 0.55f);
                DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
                int width = Math.min(dm.widthPixels - dp(40), dp(400));
                w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            d.show();
            return d;
        }

        private Btn make(final Dialog d, Btn b, final DialogInterface.OnClickListener l, final int which) {
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    d.dismiss();
                    if (l != null) l.onClick(d, which);
                }
            });
            return b;
        }
    }

    /** 最高占屏幕一定比例的 ScrollView：长文字可滚动，短文字不撑满 */
    private static final class MaxHeightScroll extends ScrollView {
        private final float ratio;

        MaxHeightScroll(Context c, float ratio) {
            super(c);
            this.ratio = ratio;
        }

        @Override
        protected void onMeasure(int w, int h) {
            int max = (int) (getResources().getDisplayMetrics().heightPixels * ratio);
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
        }
    }
}
