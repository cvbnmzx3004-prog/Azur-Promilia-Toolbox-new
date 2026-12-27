package com.azp.defog.ui;

import android.app.Activity;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import static com.azp.defog.ui.Theme.dp;

/** 顶栏：返回键 + 标题 / 副标题 + 右侧图标按钮。 */
public class AppBar extends LinearLayout {

    private final TextView title, sub;

    public AppBar(Context c, final Activity owner, CharSequence t, CharSequence s) {
        super(c);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setMinimumHeight(dp(60));

        View back = iconButton(c, "back", 22);
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { owner.finish(); }
        });
        addView(back, Ui.size(40, 40));

        LinearLayout box = Ui.vbox(c);
        title = Ui.oneLine(Ui.bold(c, t, 19, Theme.INK));
        sub = Ui.oneLine(Ui.text(c, s == null ? "" : s, 12, Theme.INK2));
        sub.setVisibility(s == null || s.length() == 0 ? GONE : VISIBLE);
        box.addView(title);
        LayoutParams sp = Ui.row(0, 3, 0, 0);
        box.addView(sub, sp);
        LayoutParams bp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        bp.leftMargin = dp(12);
        bp.rightMargin = dp(8);
        addView(box, bp);
    }

    public void setTitle(CharSequence t) { title.setText(t); }

    public void setSubtitle(CharSequence s) {
        sub.setText(s);
        sub.setVisibility(s == null || s.length() == 0 ? GONE : VISIBLE);
    }

    /** 右侧加一个图标按钮 */
    public View addAction(String icon, OnClickListener l) {
        View b = iconButton(getContext(), icon, 20);
        b.setOnClickListener(l);
        LayoutParams p = Ui.size(40, 40);
        p.leftMargin = dp(8);
        addView(b, p);
        return b;
    }

    /** 圆形图标按钮（浅色卡面 / 玻璃两种） */
    public static View iconButton(Context c, String icon, float iconDp) {
        FrameLayout f = new FrameLayout(c);
        f.setBackground(Ui.round(Theme.SURFACE, 20, Theme.STROKE, 1));
        f.setElevation(Theme.dark ? 0 : dp(1));
        f.addView(new IconView(c, icon, iconDp, Theme.INK),
                new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
        Ui.ripple(f, 20);
        Ui.pressable(f);
        return f;
    }

    public static View glassButton(Context c, String icon, float iconDp, float sizeDp) {
        FrameLayout f = new FrameLayout(c);
        f.setBackground(Ui.round(0x33FFFFFF, sizeDp / 2, 0x59FFFFFF, 1));
        f.addView(new IconView(c, icon, iconDp, 0xFFFFFFFF),
                new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
        Ui.ripple(f, sizeDp / 2);
        Ui.pressable(f);
        return f;
    }
}
