package com.azp.defog.ui;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import static com.azp.defog.ui.Theme.dp;

/** 分段选择器（服务器 / 主题等）。可给每段一行小字提示，如「待适配」。 */
public class Segmented extends LinearLayout {

    public interface OnSelect { void onSelect(int index); }

    private final LinearLayout[] segs;
    private final TextView[] titles;
    private final TextView[] subs;
    private OnSelect listener;
    private int selected = -1;

    public Segmented(Context c, String[] labels, String[] sublabels) {
        super(c);
        setOrientation(HORIZONTAL);
        setPadding(dp(4), dp(4), dp(4), dp(4));
        setBackground(Ui.round(Theme.SURFACE2, 16));
        segs = new LinearLayout[labels.length];
        titles = new TextView[labels.length];
        subs = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            LinearLayout s = new LinearLayout(c);
            s.setOrientation(VERTICAL);
            s.setGravity(Gravity.CENTER);
            TextView t = Ui.bold(c, labels[i], 13.5f, Theme.INK2);
            t.setGravity(Gravity.CENTER);
            s.addView(t);
            TextView sub = null;
            if (sublabels != null && sublabels[i] != null) {
                sub = Ui.medium(c, sublabels[i], 9.5f, Theme.INK3);
                sub.setGravity(Gravity.CENTER);
                s.addView(sub);
            }
            s.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    select(idx);
                    if (listener != null) listener.onSelect(idx);
                }
            });
            Ui.ripple(s, 12);
            segs[i] = s;
            titles[i] = t;
            subs[i] = sub;
            addView(s, new LayoutParams(0, dp(40), 1f));
        }
    }

    public Segmented onSelect(OnSelect l) {
        listener = l;
        return this;
    }

    public int selected() {
        return selected;
    }

    public void select(int i) {
        selected = i;
        for (int k = 0; k < segs.length; k++) {
            boolean on = k == i;
            segs[k].setBackground(on ? Ui.round(Theme.dark ? Theme.PRIMARY_S : Theme.SURFACE, 12)
                    : Ui.round(Color.TRANSPARENT, 12));
            segs[k].setElevation(on && !Theme.dark ? dp(1.5f) : 0);
            titles[k].setTextColor(on ? Theme.PRIMARY_D : Theme.INK2);
            if (subs[k] != null) subs[k].setTextColor(on ? Theme.PRIMARY_D : Theme.INK3);
        }
    }
}
