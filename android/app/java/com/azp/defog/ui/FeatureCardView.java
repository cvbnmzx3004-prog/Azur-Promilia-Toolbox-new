package com.azp.defog.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.azp.defog.Feature;

import static com.azp.defog.ui.Theme.dp;

/** 首页功能卡片：背景美术 + 玻璃图标块 + 标题说明 + 小标签。由 {@link Feature} 生成。 */
public final class FeatureCardView {

    private FeatureCardView() { }

    public static View create(final Context c, final Feature f) {
        FrameLayout card = new FrameLayout(c);
        Ui.clipRound(card, 22);
        card.setBackground(Ui.round(Theme.SURFACE, 22, Theme.STROKE, 1));
        card.setElevation(Theme.dark ? 0 : dp(3));

        card.addView(new ArtView(c, f.artSlot()).scrim(ArtView.Scrim.LEFT),
                new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout row = Ui.hbox(c);
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        row.addView(Ui.tile(c, f.icon, Ui.Tone.GLASS, 44, 24));
        row.addView(Ui.space(c, 13, 1));

        LinearLayout tx = Ui.vbox(c);
        LinearLayout titleRow = Ui.hbox(c);
        TextView t = Ui.bold(c, f.title, 18, Color.WHITE);
        t.setShadowLayer(dp(3), 0, dp(1), 0x66001E3C);
        Ui.oneLine(t);
        titleRow.addView(t);
        if (f.badge != null) {
            titleRow.addView(Ui.space(c, 8, 1));
            titleRow.addView(Ui.pill(c, f.badge, Ui.Tone.GOLD, "sparkle"));
        }
        tx.addView(titleRow);
        TextView d = Ui.text(c, f.desc, 12, 0xE0FFFFFF);
        d.setLineSpacing(dp(2), 1f);
        tx.addView(d, Ui.row(0, 3, 0, 0));
        if (f.tags.length > 0) {
            FlowLayout tags = new FlowLayout(c, 5, 4);
            for (String s : f.tags) tags.addView(Ui.pill(c, s, Ui.Tone.GLASS));
            tx.addView(tags, Ui.row(0, 8, 0, 0));
        }
        row.addView(tx, Ui.weight(1));

        FrameLayout go = new FrameLayout(c);
        go.setBackground(Ui.round(0x38FFFFFF, 15, 0x59FFFFFF, 1));
        go.addView(new IconView(c, "chevron", 16, Color.WHITE, 2.2f),
                new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        LinearLayout.LayoutParams gp = Ui.size(30, 30);
        gp.leftMargin = dp(8);
        row.addView(go, gp);

        card.addView(row, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER_VERTICAL));

        card.setMinimumHeight(dp(108));
        Ui.ripple(card, 22);
        Ui.pressable(card);
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (f.target != null) c.startActivity(new Intent(c, f.target));
            }
        });
        return card;
    }

    /** 「更多功能筹备中」虚线占位卡 */
    public static View placeholder(Context c) {
        LinearLayout row = Ui.hbox(c);
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        row.setBackground(Ui.dashed(Theme.STROKE, 22));
        row.addView(Ui.tile(c, "plus", Ui.Tone.NEUTRAL, 40, 22));
        row.addView(Ui.space(c, 13, 1));
        LinearLayout tx = Ui.vbox(c);
        tx.addView(Ui.bold(c, "更多功能筹备中", 14.5f, Theme.INK2));
        tx.addView(Ui.text(c, "新功能上线后会自动出现在这里", 12, Theme.INK3), Ui.row(0, 3, 0, 0));
        row.addView(tx, Ui.weight(1));
        row.setMinimumHeight(dp(78));
        return row;
    }
}
