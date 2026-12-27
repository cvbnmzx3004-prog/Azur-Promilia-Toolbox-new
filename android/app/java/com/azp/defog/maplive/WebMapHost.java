package com.azp.defog.maplive;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import com.azp.defog.RunLog;

/**
 * 浮窗用的联网星图网页，全进程只有一个：浮窗小地图和全屏地图轮流把它接到自己的窗口里（换父布局，不重新加载）。
 * 所以在全屏里勾的筛选、切的世界等级，收回小窗后原样还在，也只占一份内存。
 *
 * 没人显示时网页暂停（不跑脚本、不刷新）；放着超过 IDLE_MS 就销毁，把内存还给游戏，下次再打开时重新加载。
 * App 里的「互动地图」页是另一个 WebView，不走这里。只在主线程上用。
 */
public final class WebMapHost {

    private static final long IDLE_MS = 15 * 60000L, RETRY_MS = 60000L;
    private static final String TAG = "星图";

    private static WebMapHost inst;

    public static WebMapHost get(Context c) {
        if (inst == null) inst = new WebMapHost(c.getApplicationContext());
        return inst;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private WebMapLink link;
    private Object owner;
    private WebMapLink.Listener listener;
    private long brokenAt = Long.MIN_VALUE / 2;

    private final Runnable idle = new Runnable() {
        @Override public void run() { if (owner == null) drop(); }
    };

    private WebMapHost(Context app) { this.app = app; }

    /** owner 正在显示网页时返回连接，否则 null */
    public WebMapLink link(Object owner) { return owner != null && owner == this.owner ? link : null; }

    /**
     * 把网页接到 box 的第 index 层。已经被别的窗口占着就直接接过来。
     * @param view WebMapLink.FULL / MINI
     * @return false = 系统网页组件用不了（调用方退回本地底图）
     */
    public boolean show(Object owner, ViewGroup box, int index, FrameLayout.LayoutParams lp, String view, WebMapLink.Listener l) {
        main.removeCallbacks(idle);
        if (web == null && !create()) return false;
        if (this.owner == owner && web.getParent() == box) { web.setLayoutParams(lp); return true; }
        if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
        this.owner = owner;
        listener = l;
        web.setVisibility(View.VISIBLE);
        box.addView(web, index, lp);
        web.onResume();
        link.setView(view);
        link.start();
        return true;
    }

    /** owner 不再显示网页：摘下来、暂停。已经被别的窗口接走了就什么都不做 */
    public void hide(Object owner) {
        if (owner == null || owner != this.owner) return;
        this.owner = null;
        listener = null;
        if (web == null) return;
        link.stop();
        if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
        web.onPause();
        main.removeCallbacks(idle);
        main.postDelayed(idle, IDLE_MS);
    }

    private void drop() {
        WebView w = web;
        web = null;
        if (link != null) link.stop();
        link = null;
        if (w == null) return;
        try {
            if (w.getParent() instanceof ViewGroup) ((ViewGroup) w.getParent()).removeView(w);
            w.stopLoading();
            w.destroy();
        } catch (Throwable ignored) { }
    }

    private boolean create() {
        if (SystemClock.elapsedRealtime() - brokenAt < RETRY_MS) return false;
        final WebView w;
        try {
            w = new WebView(app);
        } catch (Throwable t) {                         // 系统 WebView 正在更新 / 被停用
            brokenAt = SystemClock.elapsedRealtime();
            RunLog.i(TAG, "创建网页失败：" + t);
            return false;
        }
        WebMapLink.secure(w.getSettings());
        w.setBackgroundColor(0xFF0A1325);
        final WebMapLink k = new WebMapLink(app, w, new WebMapLink.Listener() {
            @Override public void onWebMapChanged() { if (listener != null) listener.onWebMapChanged(); }
        });
        w.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                return !WebMapLink.trusted(u);           // 浮窗里不跳到别的网站
            }
            @Override public void onPageStarted(WebView v, String url, Bitmap fav) { k.onPageStarted(); }
            @Override public void onPageFinished(WebView v, String url) { k.onPageFinished(); }
            @Override public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) k.onPageFailed();
            }
            /** 玩游戏时内存紧张，系统可能杀掉网页进程：不处理的话整个工具会跟着崩 */
            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                RunLog.i(TAG, "网页进程被系统结束（多半是内存不足），先用本地底图");
                WebMapLink.Listener l = listener;
                owner = null; listener = null;
                brokenAt = SystemClock.elapsedRealtime();
                if (web == v) drop();
                if (l != null) l.onWebMapChanged();
                return true;
            }
        });
        web = w;
        link = k;
        return true;
    }
}
