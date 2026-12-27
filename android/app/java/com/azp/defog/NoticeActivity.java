package com.azp.defog;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.azp.defog.ui.IconView;
import com.azp.defog.ui.Page;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.azp.defog.ui.Theme.dp;

/**
 * 完整注意事项页。文案全部来自 {@link Notice#ITEMS}，改措辞只改 Notice.java：
 *   "【…】" 开头的行 = 分节标题；"1. …" = 编号条目；"· …" = 圆点条目。
 * 含「风险」二字的分节用警示色，其余用主色。
 */
public class NoticeActivity extends BaseActivity {

    private static final Pattern NUM = Pattern.compile("^(\\d+)\\.\\s*(.*)$", Pattern.DOTALL);

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        Page p = Page.create(this, "注意事项", "使用前请完整阅读");

        p.add(Ui.note(this, "warn", Ui.Tone.WARN,
                "经本工具修改的资源文件未做反作弊测试，封号风险由使用者自行承担。"), Ui.row(0, 4, 0, 0));

        LinearLayout card = null;
        Ui.Tone tone = Ui.Tone.PRIMARY;
        int sectionIdx = 0;
        boolean first = true;
        for (String raw : Notice.ITEMS) {
            String s = raw.trim();
            if (s.length() == 0) continue;

            if (s.startsWith("【")) {
                String title = s.replace("【", "").replace("】", "");
                tone = title.contains("风险") ? Ui.Tone.WARN : Ui.Tone.PRIMARY;
                p.add(Ui.section(this, title, null));
                card = Ui.vbox(this);
                Ui.card(card, 20);
                if (tone == Ui.Tone.WARN) card.setBackground(Ui.round(Ui.bg(Ui.Tone.WARN), 20));
                p.add(card, Ui.row(0, 0, 0, 0));
                Ui.enter(card, sectionIdx++);
                first = true;
                continue;
            }
            if (card == null) continue;

            if (!first) {
                View line = new View(this);
                line.setBackgroundColor(tone == Ui.Tone.WARN ? Theme.alpha(Ui.fg(Ui.Tone.WARN), 0.19f) : Theme.STROKE);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
                lp.leftMargin = dp(48);
                card.addView(line, lp);
            }
            first = false;
            card.addView(itemRow(s, tone));
        }

        p.add(Ui.space(this, 1, 8));
        setContentView(p.root);
    }

    private View itemRow(String s, Ui.Tone tone) {
        String badge, body;
        Matcher m = NUM.matcher(s);
        if (m.matches()) {
            badge = m.group(1);
            body = m.group(2);
        } else if (s.startsWith("·")) {
            badge = "•";
            body = s.substring(1).trim();
        } else {
            badge = "•";
            body = s;
        }

        // 反馈区的两条带点击动作：链接 → 浏览器，QQ 群 → 复制群号
        Runnable tap = null;
        String trail = null;
        final int http = body.indexOf("http");
        if (http >= 0) {
            final String url = body.substring(http).trim();
            tap = new Runnable() { @Override public void run() { openUrl(url); } };
            trail = "link";
        } else if (body.contains("QQ 群")) {
            tap = new Runnable() { @Override public void run() { copyQQ(); } };
            trail = "copy";
        }

        LinearLayout r = Ui.hbox(this);
        r.setGravity(Gravity.TOP);
        r.setPadding(dp(14), dp(12), dp(14), dp(12));

        TextView bd = Ui.bold(this, badge, badge.length() > 1 ? 10.5f : 11.5f, Ui.fg(tone));
        bd.setGravity(Gravity.CENTER);
        bd.setBackground(Ui.round(tone == Ui.Tone.WARN ? Theme.alpha(Ui.fg(Ui.Tone.WARN), 0.15f) : Ui.bg(tone), 12));
        r.addView(bd, Ui.size(24, 24));
        r.addView(Ui.space(this, 10, 1));

        TextView t = Ui.text(this, body, 13.5f, Theme.INK);
        t.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams tp = Ui.weight(1);
        tp.topMargin = dp(2);
        r.addView(t, tp);

        if (trail != null) {
            LinearLayout.LayoutParams ip = Ui.size(18, 18);
            ip.leftMargin = dp(8);
            ip.topMargin = dp(3);
            r.addView(new IconView(this, trail, 18, Theme.INK3), ip);
        }
        if (tap != null) {
            final Runnable act = tap;
            Ui.ripple(r, 0);
            r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { act.run(); }
            });
        }
        return r;
    }
}
