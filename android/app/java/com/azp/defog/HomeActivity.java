package com.azp.defog;

import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.azp.defog.ui.AppBar;
import com.azp.defog.ui.ArtView;
import com.azp.defog.ui.FeatureCardView;
import com.azp.defog.ui.IconView;
import com.azp.defog.ui.StatusCard;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;
import com.azp.defog.ui.UiDialog;
import com.azp.defog.overlay.HudHomeCard;
import com.azp.defog.overlay.HudService;

import java.util.ArrayList;
import java.util.List;

import static com.azp.defog.ui.Theme.dp;

/**
 * 主页：星空横幅 + 连接状态 + 功能卡片（来自 {@link Features}）+ 常用工具。
 * 想加功能：去 Features.java 登记，这里不用改。
 */
public class HomeActivity extends BaseActivity {

    private StatusCard status;
    private HudHomeCard hudCard;
    private LinearLayout heroContent, body;

    @Override
    protected boolean heroTop() {
        return true;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        final ScrollView page = new ScrollView(this);
        page.setBackgroundColor(Theme.BG);
        page.setVerticalScrollBarEnabled(false);
        page.setOverScrollMode(View.OVER_SCROLL_NEVER);

        LinearLayout col = Ui.vbox(this);
        col.setClipChildren(false);
        page.addView(col, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        col.addView(buildHero(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        body = Ui.vbox(this);
        body.setPadding(dp(16), 0, dp(16), dp(28));
        body.setClipChildren(false);      // 授权卡用了负上边距，不能被裁掉
        body.setClipToPadding(false);
        col.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int idx = 0;

        // ---- 连接状态（压在横幅下沿）----
        status = new StatusCard(this, true, new Runnable() {
            @Override public void run() { requestShizuku(); }
        });
        LinearLayout.LayoutParams sp = Ui.row(0, -40, 0, 0);
        body.addView(status, sp);
        Ui.enter(status, idx++);

        // ---- 游戏内浮窗（开关放在这里：以后互动地图的小地图页也用它）----
        hudCard = new HudHomeCard(this);
        body.addView(hudCard, Ui.row(0, 12, 0, 0));
        Ui.enter(hudCard, idx++);

        // ---- 功能卡片（按分组）----
        List<String> groups = new ArrayList<>();
        for (Feature f : Features.all()) if (!groups.contains(f.group)) groups.add(f.group);
        for (String g : groups) {
            int n = 0;
            for (Feature f : Features.all()) if (f.group.equals(g)) n++;
            View sec = Ui.section(this, g, n + " 项");
            body.addView(sec);
            for (Feature f : Features.all()) {
                if (!f.group.equals(g)) continue;
                View card = FeatureCardView.create(this, f);
                body.addView(card, Ui.row(0, 0, 0, 12));
                Ui.enter(card, idx++);
            }
        }
        if (Features.SHOW_PLACEHOLDER) {
            View more = FeatureCardView.placeholder(this);
            body.addView(more, Ui.row(0, 0, 0, 4));
            Ui.enter(more, idx++);
        }

        // ---- 常用工具 ----
        body.addView(Ui.section(this, "工具", null));
        LinearLayout quick = Ui.hbox(this);
        Ui.card(quick, 20);
        quick.setPadding(dp(6), dp(12), dp(6), dp(12));
        quick.addView(quickTile("注意事项", "warn", Ui.Tone.WARN, new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, NoticeActivity.class)); }
        }), Ui.weight(1));
        quick.addView(quickTile("运行日志", "log", Ui.Tone.PRIMARY, new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, LogActivity.class)); }
        }), Ui.weight(1));
        quick.addView(quickTile("检查更新", "update", Ui.Tone.OK, new View.OnClickListener() {
            @Override public void onClick(View v) { checkUpdate(); }
        }), Ui.weight(1));
        quick.addView(quickTile("关于 · 反馈", "heart", Ui.Tone.GOLD, new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, AboutActivity.class)); }
        }), Ui.weight(1));
        body.addView(quick);
        Ui.enter(quick, idx++);

        // ---- 页脚 ----
        TextView foot = Ui.text(this, "", 11, Theme.INK3);
        foot.setGravity(Gravity.CENTER);
        foot.setLineSpacing(dp(4), 1f);
        foot.setText("免费开源（GPL-3.0） · 本工具与游戏及运营方无隶属关系\n遇到问题？复制「运行日志」发到 QQ 2 群 " + QQ_GROUP + "（1 群已满；点此复制群号）");
        foot.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { copyQQ(); }
        });
        body.addView(foot, Ui.row(8, 18, 8, 0));

        // 边到边：横幅内容避开状态栏，列表底部避开导航栏
        page.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                heroContent.setPadding(dp(16), in.getSystemWindowInsetTop(), dp(16), 0);
                body.setPadding(dp(16), 0, dp(16), dp(28) + in.getSystemWindowInsetBottom());
                return in;
            }
        });

        setContentView(page);

        RunLog.setFallbackDir(getExternalFilesDir(null));
        RunLog.init(this);
        Shell.detect();
        ensureAllFilesAccess();
        showFirstRunNotice();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Shell.detect();
        if (status != null) status.refresh();
        // 开了浮窗又在系统设置页授完权回来：确保浮窗服务在跑，卡片上的状态也要更新
        HudService.sync(this);
        if (hudCard != null) hudCard.refresh();
    }

    @Override
    protected void onPermChanged() {
        if (status != null) status.refresh();
        if (hudCard != null) hudCard.refresh();
    }

    // ---------------- 横幅 ----------------

    private View buildHero() {
        FrameLayout hero = new FrameLayout(this);
        hero.setMinimumHeight(dp(236));
        hero.addView(new ArtView(this, "hero"), new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        View fade = new View(this);
        fade.setBackground(Ui.vertical(Theme.alpha(Theme.BG, 0f), Theme.BG, 0));
        hero.addView(fade, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(90), Gravity.BOTTOM));

        heroContent = Ui.vbox(this);
        heroContent.setPadding(dp(16), 0, dp(16), 0);

        // 品牌行
        LinearLayout brand = Ui.hbox(this);
        LinearLayout logo = new LinearLayout(this);
        logo.setGravity(Gravity.CENTER);
        logo.setBackground(Ui.round(0x38FFFFFF, 11, 0x66FFFFFF, 1));
        logo.addView(new IconView(this, "sparkle", 18, Color.WHITE), Ui.size(18, 18));
        brand.addView(logo, Ui.size(34, 34));
        TextView cap = Ui.bold(this, "STARFIELD TOOLBOX", 10.5f, 0xE0FFFFFF);
        cap.setLetterSpacing(0.2f);
        brand.addView(cap, withLeft(Ui.weight(1), 10));
        View logBtn = AppBar.glassButton(this, "log", 19, 38);
        logBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, LogActivity.class)); }
        });
        brand.addView(logBtn, Ui.size(38, 38));
        View infoBtn = AppBar.glassButton(this, "info", 20, 38);
        infoBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, AboutActivity.class)); }
        });
        LinearLayout.LayoutParams ip = Ui.size(38, 38);
        ip.leftMargin = dp(8);
        brand.addView(infoBtn, ip);
        heroContent.addView(brand, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        // 标题
        SpannableString title = new SpannableString("蓝色星原 · 工具箱");
        title.setSpan(new ForegroundColorSpan(0xFFFFE08A), 4, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView h1 = Ui.bold(this, title, 31, Color.WHITE);
        h1.setLetterSpacing(0.02f);
        h1.setShadowLayer(dp(8), 0, dp(2), 0x73082870);
        heroContent.addView(h1, Ui.row(0, 34, 0, 0));

        LinearLayout sub = Ui.hbox(this);
        sub.addView(Ui.pill(this, "非官方玩家工具", Ui.Tone.GLASS));
        sub.addView(Ui.space(this, 6, 1));
        sub.addView(Ui.pill(this, "v" + versionName(), Ui.Tone.GLASS));
        heroContent.addView(sub, Ui.row(0, 10, 0, 0));

        hero.addView(heroContent, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        return hero;
    }

    private static LinearLayout.LayoutParams withLeft(LinearLayout.LayoutParams p, float leftDp) {
        p.leftMargin = dp(leftDp);
        return p;
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    private View quickTile(String label, String icon, Ui.Tone tone, View.OnClickListener l) {
        LinearLayout t = Ui.vbox(this);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(0, dp(4), 0, dp(4));
        t.addView(Ui.tile(this, icon, tone, 44, 22));
        TextView tv = Ui.bold(this, label, 11.5f, Theme.INK2);
        tv.setGravity(Gravity.CENTER);
        t.addView(tv, Ui.row(0, 8, 0, 0));
        t.setOnClickListener(l);
        Ui.ripple(t, 14);
        Ui.pressable(t);
        return t;
    }

    // ---------------- 首次进入的引导 ----------------

    /** /sdcard 根目录要"所有文件访问"权限，否则日志读写会 EACCES */
    private void ensureAllFilesAccess() {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        try {
            if (android.os.Environment.isExternalStorageManager()) return;
            new UiDialog.Builder(this)
                    .setTitle("需要「所有文件访问」权限")
                    .setTone(UiDialog.Tone.WARN)
                    .setIcon("folder")
                    .setMessage("工具要在 /sdcard/反虚化备份/ 里写日志和备份，\n"
                            + "安卓 11 以后需要授予「所有文件访问」。\n\n"
                            + "点「去授权」→ 找到本工具 → 打开开关，然后返回。")
                    .setPositiveButton("去授权", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            try {
                                Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                                i.setData(android.net.Uri.parse("package:" + getPackageName()));
                                startActivity(i);
                            } catch (Exception e) {
                                try {
                                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                                } catch (Exception ignored) { }
                            }
                        }
                    })
                    .setNegativeButton("稍后", null).show();
        } catch (Throwable ignored) { }
    }

    private void showFirstRunNotice() {
        final android.content.SharedPreferences p = getSharedPreferences("azp", MODE_PRIVATE);
        if (p.getBoolean("noticeAccepted", false)) return;
        new UiDialog.Builder(this)
                .setTitle("使用前必读")
                .setCancelable(false)
                .setMessage(Notice.CORE)
                .setPositiveButton("我已阅读并同意", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { p.edit().putBoolean("noticeAccepted", true).apply(); }
                })
                .setNeutralButton("查看完整条款", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        startActivity(new Intent(HomeActivity.this, NoticeActivity.class));
                        showFirstRunNotice();
                    }
                })
                .show();
    }
}
