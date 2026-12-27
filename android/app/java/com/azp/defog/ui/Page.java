package com.azp.defog.ui;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import static com.azp.defog.ui.Theme.dp;

/**
 * 子页面骨架：状态栏占位 + 顶栏 + 忙碌进度线 + 可滚动内容区。
 *   Page p = Page.create(this, "标题", "副标题");
 *   p.content.addView(...);
 *   setContentView(p.root);
 */
public final class Page {

    public final LinearLayout root;
    public final LinearLayout content;
    public final ScrollView scroll;
    public final AppBar bar;
    public final IndeterminateLine busyLine;

    private final View topInset;
    private LinearLayout body;
    private boolean bodyPadded;
    private int insetBottom;

    private Page(LinearLayout root, LinearLayout content, ScrollView scroll, AppBar bar, IndeterminateLine line, View topInset) {
        this.root = root;
        this.content = content;
        this.scroll = scroll;
        this.bar = bar;
        this.busyLine = line;
        this.topInset = topInset;
    }

    public static Page create(Activity a, CharSequence title, CharSequence subtitle) {
        final LinearLayout root = Ui.vbox(a);
        root.setBackgroundColor(Theme.BG);

        final View topInset = new View(a);
        root.addView(topInset, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0));

        AppBar bar = new AppBar(a, a, title, subtitle);
        LinearLayout.LayoutParams bp = Ui.row(16, 0, 16, 0);
        root.addView(bar, bp);

        IndeterminateLine line = new IndeterminateLine(a);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        lp.setMargins(dp(16), dp(2), dp(16), dp(6));
        root.addView(line, lp);

        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setFillViewport(false);
        final LinearLayout content = Ui.vbox(a);
        content.setPadding(dp(16), dp(4), dp(16), dp(28));
        sv.addView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Page page = new Page(root, content, sv, bar, line, topInset);

        // 边到边：状态栏高度、导航栏高度
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                ViewGroup.LayoutParams p = topInset.getLayoutParams();
                p.height = in.getSystemWindowInsetTop();
                topInset.setLayoutParams(p);
                page.insetBottom = in.getSystemWindowInsetBottom();
                content.setPadding(dp(16), dp(4), dp(16), dp(28) + page.insetBottom);
                page.applyBody();
                return in;
            }
        });
        return page;
    }

    /**
     * 不需要整页滚动的页面（运行日志、内嵌网页）：把滚动容器换成一个撑满剩余空间的 body 并返回。
     * @param padded true：左右 16dp 内边距（日志）；false：贴边（网页）
     */
    public LinearLayout fill(boolean padded) {
        root.removeView(scroll);
        body = Ui.vbox(root.getContext());
        bodyPadded = padded;
        applyBody();
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return body;
    }

    private void applyBody() {
        if (body == null) return;
        int side = bodyPadded ? dp(16) : 0;
        body.setPadding(side, bodyPadded ? dp(4) : 0, side, (bodyPadded ? dp(20) : 0) + insetBottom);
    }

    /** 顶栏下的进度线 */
    public void setBusy(boolean busy) {
        busyLine.setRunning(busy);
    }

    public void add(View v) {
        content.addView(v);
    }

    public void add(View v, ViewGroup.LayoutParams lp) {
        content.addView(v, lp);
    }
}
