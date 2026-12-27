package com.azp.defog;

import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.azp.defog.ui.Art;
import com.azp.defog.ui.ArtView;
import com.azp.defog.ui.IconView;
import com.azp.defog.ui.Page;
import com.azp.defog.ui.Segmented;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;

import java.util.List;

import static com.azp.defog.ui.Theme.dp;

/** 关于 · 反馈：作者与链接、外观（深浅色）、素材与许可。 */
public class AboutActivity extends BaseActivity {

    /** GPL-3.0 全文（网页） */
    private static final String GPL_URL = "https://www.gnu.org/licenses/gpl-3.0.html";
    /** 源码仓库地址。发版前填上（GPL 要求让使用者能拿到对应源码）；留空时只显示文字说明。 */
    private static final String SOURCE_URL = "https://github.com/cvbnmzx3004-prog/Azur-Promilia-Toolbox-new";


    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        Page p = Page.create(this, "关于 · 反馈", "作者、链接、外观与素材许可");

        // ---- 横幅 ----
        FrameLayout banner = new FrameLayout(this);
        Ui.clipRound(banner, 24);
        banner.addView(new ArtView(this, "about").scrim(ArtView.Scrim.LEFT),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout bt = Ui.vbox(this);
        bt.setGravity(Gravity.CENTER_VERTICAL);
        bt.setPadding(dp(20), 0, dp(20), 0);
        bt.addView(Ui.bold(this, "蓝色星原 · 工具箱", 20, Color.WHITE));
        TextView sub = Ui.text(this, "非官方玩家工具 · v" + versionName(), 12.5f, 0xCCFFFFFF);
        bt.addView(sub, Ui.row(0, 5, 0, 0));
        TextView by = Ui.text(this, "作者：望无止　·　免费开源（GPL-3.0）", 12, 0xB3FFFFFF);
        bt.addView(by, Ui.row(0, 3, 0, 0));
        banner.addView(bt, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.add(banner, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(132)));
        Ui.enter(banner, 0);

        // ---- 链接 ----
        p.add(Ui.section(this, "作者与反馈", null));
        LinearLayout links = Ui.vbox(this);
        Ui.card(links, 20);
        links.addView(linkRow("tv", "作者 B 站主页", "space.bilibili.com/178541178", "link", new Runnable() {
            @Override public void run() { openUrl(BILI_URL); }
        }));
        links.addView(divider());
        links.addView(linkRow("chat", "QQ 反馈群", "2 群 " + QQ_GROUP + "（1 群已满）　点击复制", "copy", new Runnable() {
            @Override public void run() { copyQQ(); }
        }));
        links.addView(divider());
        
        links.addView(divider());
        links.addView(linkRow("update", "检查更新", "当前 v" + versionName(), "chevron", new Runnable() {
            @Override public void run() { checkUpdate(); }
        }));
        p.add(links);

        // ---- 外观 ----
        p.add(Ui.section(this, "外观", null));
        final Segmented seg = new Segmented(this, new String[]{"跟随系统", "浅色", "深色"}, null);
        seg.select(clampMode(Theme.mode(this)));
        seg.onSelect(new Segmented.OnSelect() {
            @Override public void onSelect(int i) {
                if (i == Theme.mode(AboutActivity.this)) return;
                Theme.setMode(AboutActivity.this, i);
                recreate();   // 按新配色重建本页；其它页面回到前台时由 BaseActivity.onResume 重建
            }
        });
        p.add(seg);

        // ---- 素材与许可 ----
        p.add(Ui.section(this, "素材与许可", null));
        LinearLayout lic = Ui.vbox(this);
        Ui.card(lic, 20);
        lic.setPadding(dp(16), dp(14), dp(16), dp(14));

        boolean real = Art.anyArt(this);
        lic.addView(licLine(real
                ? "界面使用了下列图片作为装饰。图片版权归各自权利人（《蓝色星原：旅谣》及其发行方）所有，仅作玩家向非商业展示，本工具不对其主张任何权利。"
                : "界面里的星空、云层与插画都是程序现场绘制的原创图形，没有使用任何游戏素材。"));
        if (real) {
            List<String[]> cr = Art.credits(this);
            if (cr.isEmpty()) {
                lic.addView(licLine("图片来源与署名：见发布页说明。"), Ui.row(0, 8, 0, 0));
            }
            // 每条是 {槽位, 署名}；同一署名只列一次
            java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
            for (String[] c : cr) {
                if (c.length > 1 && c[1] != null && c[1].trim().length() > 0) seen.add(c[1].trim());
            }
            for (String who : seen) lic.addView(licLine("· " + who), Ui.row(0, 6, 0, 0));
        }
        lic.addView(hairline(0, 12));
        lic.addView(licLine("· 本工具代码：© 2025–2026 望无止，自 1.3 起按 GNU GPL v3.0 授权（1.2.0011 及更早版本为 MIT）。"));
        lic.addView(licLine("· 本程序不提供任何担保；你可以在 GPL-3.0 的条件下再分发或修改它（须同样开放源码、保留本声明）。"), Ui.row(0, 6, 0, 0));
        lic.addView(linkLine("· 许可全文：gnu.org/licenses/gpl-3.0（点此打开）", GPL_URL), Ui.row(0, 6, 0, 0));
        if (SOURCE_URL.length() > 0) {
            lic.addView(linkLine("· 源代码：" + SOURCE_URL.replace("https://", "") + "（点此打开）", SOURCE_URL), Ui.row(0, 6, 0, 0));
        } else {
            lic.addView(licLine("· 源代码：见作者 B 站主页或 QQ 群 " + QQ_GROUP + " 的发布说明。"), Ui.row(0, 6, 0, 0));
        }
        lic.addView(licLine("· 互动地图数据：星原档案室 promilia.wiki，CC BY-NC 4.0（署名、非商业）"), Ui.row(0, 6, 0, 0));
        lic.addView(licLine("· Shizuku API：MIT；AndroidX Annotation：Apache-2.0"), Ui.row(0, 6, 0, 0));
        lic.addView(licLine("· 本工具与游戏公司、promilia.wiki 均无隶属或背书关系。"), Ui.row(0, 6, 0, 0));
        p.add(lic);

        p.add(Ui.space(this, 1, 8));
        setContentView(p.root);
    }

    // ---------------- 小件 ----------------

    private View linkRow(String icon, String title, String desc, String trail, final Runnable tap) {
        LinearLayout r = Ui.hbox(this);
        r.setPadding(dp(14), dp(12), dp(14), dp(12));
        r.addView(Ui.tile(this, icon, Ui.Tone.PRIMARY, 38, 19));
        LinearLayout m = Ui.vbox(this);
        m.addView(Ui.bold(this, title, 14.5f, Theme.INK));
        m.addView(Ui.oneLine(Ui.text(this, desc, 12, Theme.INK3)), Ui.row(0, 2, 0, 0));
        LinearLayout.LayoutParams mp = Ui.weight(1);
        mp.leftMargin = dp(12);
        r.addView(m, mp);
        r.addView(new IconView(this, trail, 18, Theme.INK3), Ui.size(18, 18));
        Ui.ripple(r, 0);
        r.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { tap.run(); }
        });
        return r;
    }

    private View divider() {
        return hairline(64, 0);
    }

    /** 1px 分隔线；leftDp 缩进，vDp 上下留白 */
    private View hairline(float leftDp, float vDp) {
        View v = new View(this);
        v.setBackgroundColor(Theme.STROKE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.leftMargin = dp(leftDp);
        lp.topMargin = dp(vDp);
        lp.bottomMargin = dp(vDp);
        v.setLayoutParams(lp);
        return v;
    }

    private TextView linkLine(String s, final String url) {
        TextView t = licLine(s);
        t.setTextColor(Theme.PRIMARY);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openUrl(url); }
        });
        return t;
    }

    private TextView licLine(String s) {
        TextView t = Ui.text(this, s, 12.5f, Theme.INK2);
        t.setLineSpacing(dp(3), 1f);
        return t;
    }

    private static int clampMode(int m) {
        return m < 0 || m > 2 ? 0 : m;
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return ""; }
    }
}
