package com.azp.defog.overlay;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.azp.defog.ui.Btn;
import com.azp.defog.ui.Segmented;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;

import static com.azp.defog.ui.Theme.dp;

/**
 * 主界面上的「游戏内浮窗」卡片：一句话状态 + 关 / 开 + 进设置页。
 * 浮窗以后不只给体力助手用（互动地图的小地图页也会放进去），所以开关放在主界面，不放在某个功能里。
 * 具体的开启 / 权限 / 风险说明都在 {@link HudControl}，这里只管显示和点击。
 */
public final class HudHomeCard extends LinearLayout {

    private final Activity act;
    private final TextView vStatus;
    private final Segmented seg;

    public HudHomeCard(Activity a) {
        super(a);
        act = a;
        setOrientation(VERTICAL);
        Ui.card(this, 20);
        setPadding(dp(16), dp(14), dp(16), dp(14));

        LinearLayout head = Ui.hbox(a);
        head.addView(Ui.tile(a, "tv", Ui.Tone.PRIMARY, 40, 22));
        head.addView(Ui.space(a, 12, 1));
        LinearLayout m = Ui.vbox(a);
        m.addView(Ui.bold(a, "游戏内浮窗", 15, Theme.INK));
        vStatus = Ui.text(a, "", 12.5f, Theme.INK2);
        vStatus.setLineSpacing(dp(2), 1f);
        m.addView(vStatus, Ui.row(0, 3, 0, 0));
        head.addView(m, Ui.weight(1));
        addView(head, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout ctl = Ui.hbox(a);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        seg = new Segmented(a, new String[]{"关闭", "开启"}, null);
        seg.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) {
                HudControl.setEnabled(act, i == 1, true, new HudControl.Done() {
                    @Override public void done(boolean enabled) {
                        refresh();
                        if (enabled) HudControl.hintUsageAccessIfNeeded(act);
                    }
                });
            }
        });
        ctl.addView(seg, Ui.weight(1));
        Btn set = new Btn(a, Btn.Kind.TONAL, "设置", null, true);
        set.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { act.startActivity(new Intent(act, HudActivity.class)); }
        });
        LayoutParams sp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        sp.leftMargin = dp(10);
        ctl.addView(set, sp);
        addView(ctl, Ui.row(0, 12, 0, 0));

        refresh();
    }

    /** 回到主界面 / 授权回来时调：重读开关和权限状态 */
    public void refresh() {
        vStatus.setText(HudControl.summary(act));
        seg.select(HudPrefs.enabled(act) ? 1 : 0);
    }
}
