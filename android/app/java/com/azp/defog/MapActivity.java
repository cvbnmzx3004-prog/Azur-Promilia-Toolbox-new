package com.azp.defog;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.azp.defog.maplive.MapRuntime;
import com.azp.defog.maplive.MapScreenView;
import com.azp.defog.maplive.WebMapLink;
import com.azp.defog.ui.Btn;
import com.azp.defog.ui.IconView;
import com.azp.defog.ui.Page;
import com.azp.defog.ui.Theme;
import com.azp.defog.ui.Ui;

import static com.azp.defog.ui.Theme.dp;

/**
 * 内嵌星原档案室互动地图（第三方，需联网）。
 * 只有这一个界面用网络；反虚化功能完全离线。
 *
 * 界面（顶栏、署名条、加载线、离线提示）是新设计；WebView 的安全设置、
 * 受信主机判断、文件选择、下载处理都和原来一致。
 */
public class MapActivity extends BaseActivity {

    private static final String MAP_URL = "https://promilia.wiki/interactive-map/index.html";
    private static final String LICENSE_URL = "https://promilia.wiki/license";
    private static final int REQ_PICK_FILE = 2001;

    private WebView web;
    private MapScreenView syncView;
    private String lastNote = "";
    private static final int SYNC_OFF = 0, SYNC_ONLINE = 1, SYNC_LOCAL = 2;
    private int syncMode = SYNC_OFF;
    /** 在线星图同步：位置 / 100 米圈 / 迷雾画进网页（和游戏内全屏浮窗的「联网星图」同一套） */
    private WebMapLink link;

    private MapActivity thiz() { return this; }

    private void showSyncMenu() {
        final String[] items = { "关闭同步", "在线星图同步（联网星图 + 位置 + 迷雾）", "本地底图同步（离线地图包 + 迷雾）" };
        new AlertDialog.Builder(this).setTitle("地图同步").setItems(items, new android.content.DialogInterface.OnClickListener() {
            @Override public void onClick(android.content.DialogInterface d, int which) {
                setSyncMode(which);
            }
        }).show();
    }
    private Page page;
    private View errorBox;
    private boolean failed = false;
    private ValueCallback<Uri[]> pendingChooser;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        page = Page.create(this, "互动地图", "promilia.wiki · 需联网");
        page.bar.addAction("refresh", new View.OnClickListener() {
            @Override public void onClick(View v) { reloadMap(); }
        });
        page.bar.addAction("map", new View.OnClickListener() {
            @Override public void onClick(View v) { showSyncMenu(); }
        });
        page.bar.addAction("link", new View.OnClickListener() {
            @Override public void onClick(View v) {
                String u = web != null ? web.getUrl() : null;
                openUrl(u == null || u.length() == 0 || "about:blank".equals(u) ? MAP_URL : u);
            }
        });
        LinearLayout root = page.root;
        LinearLayout body = page.fill(false);

        // 署名（许可要求：来源 + 许可），点一下打开许可页
        LinearLayout credit = Ui.hbox(this);
        credit.setBackground(Ui.round(Theme.PRIMARY_S, 12));
        credit.setPadding(dp(11), dp(8), dp(11), dp(8));
        credit.addView(new IconView(this, "info", 15, Theme.PRIMARY), Ui.size(15, 15));
        credit.addView(Ui.space(this, 8, 1));
        TextView ct = Ui.text(this, "数据来源：星原档案室／普罗米利亚星图 · promilia.wiki（CC BY-NC 4.0）  许可：promilia.wiki/license",
                10.5f, Theme.INK2);
        ct.setLineSpacing(dp(2), 1f);
        credit.addView(ct, Ui.weight(1));
        Ui.ripple(credit, 12);
        credit.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openUrl(LICENSE_URL); }
        });
        LinearLayout.LayoutParams cp = Ui.row(16, 0, 16, 8);
        body.addView(credit, cp);

        // 网页 + 离线提示（叠放）
        FrameLayout holder = new FrameLayout(this);
        web = new WebView(this);
        web.setBackgroundColor(Theme.BG);
        holder.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        errorBox = buildErrorBox();
        errorBox.setVisibility(View.GONE);
        holder.addView(errorBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        syncView = new MapScreenView(this);
        syncView.setVisibility(View.GONE);
        holder.addView(syncView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(holder, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadsImagesAutomatically(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (Build.VERSION.SDK_INT >= 26) s.setSafeBrowsingEnabled(true);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);

        link = new WebMapLink(this, web, new WebMapLink.Listener() {
            @Override public void onWebMapChanged() {
                String n = link.note();
                if (syncMode == SYNC_ONLINE && n.length() > 0 && !n.equals(lastNote)) toast(n);
                lastNote = n;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (trusted(u)) return false;
                openExternal(u);
                return true;
            }

            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap fav) {
                failed = false;
                link.onPageStarted();
                errorBox.setVisibility(View.GONE);
                page.setBusy(true);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                page.setBusy(false);
                link.onPageFinished();
                if (!failed) errorBox.setVisibility(View.GONE);
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) {
                    failed = true;
                    link.onPageFailed();
                    page.setBusy(false);
                    errorBox.setVisibility(View.VISIBLE);
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int p) {
                page.setBusy(p < 100 && !failed);
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (pendingChooser != null) pendingChooser.onReceiveValue(null);
                pendingChooser = cb;
                try {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    startActivityForResult(i, REQ_PICK_FILE);
                    return true;
                } catch (Exception e) {
                    pendingChooser = null;
                    cb.onReceiveValue(null);
                    toast("打不开文件选择器");
                    return true;
                }
            }
        });

        web.setDownloadListener(new DownloadListener() {
            public void onDownloadStart(String url, String ua, String cd, String mime, long len) {
                if (url == null || !url.startsWith("http")) { toast("该文件不支持在应用内下载，请在浏览器中打开"); return; }
                try {
                    DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
                    r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, guessName(url, mime));
                    DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                    dm.enqueue(r);
                    toast("已开始下载");
                } catch (Exception e) {
                    toast("下载失败：" + e.getMessage());
                }
            }
        });

        if (b != null) web.restoreState(b);
        else web.loadUrl(MAP_URL);
    }


    /** 切换同步模式：0 关 / 1 在线星图（网页 + 位置标记）/ 2 本地底图（本机地图包 + 迷雾） */
    private void setSyncMode(int m) {
        if (m < SYNC_OFF || m > SYNC_LOCAL) m = SYNC_OFF;
        MapRuntime rt = MapRuntime.get(this);
        int old = syncMode;
        syncMode = m;
        rt.setSync(m != SYNC_OFF);
        if (syncView != null) syncView.setVisibility(m == SYNC_LOCAL ? View.VISIBLE : View.GONE);
        link.stop();
        if (m == SYNC_ONLINE) {
            if (web != null) web.setVisibility(View.VISIBLE);
            link.start();
            if (!rt.hasMap()) toast("还没有导入地图包：位置标记需要先定位过一次");
            else toast("在线星图同步：标出位置和迷雾（不改网页原有内容）；长按可标记当天特殊奇波");
        } else if (m == SYNC_LOCAL) {
            toast("本地底图同步（离线地图包 + 迷雾）");
        } else {
            toast("已关闭地图同步");
            rt.flush();
        }
    }

    /** 离线 / 加载失败时盖在网页上的提示 */
    private View buildErrorBox() {
        LinearLayout box = Ui.vbox(this);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Theme.BG);
        box.setPadding(dp(32), dp(24), dp(32), dp(48));
        box.setClickable(true);   // 不让触摸穿透到下面的网页

        box.addView(Ui.tile(this, "net", Ui.Tone.WARN, 64, 30));

        TextView t = Ui.bold(this, "地图暂时打不开", 17, Theme.INK);
        t.setGravity(Gravity.CENTER);
        box.addView(t, Ui.row(0, 16, 0, 0));

        TextView d = Ui.text(this, "互动地图是第三方网页，需要联网。\n反虚化和改帧率不受影响，全程离线。", 13, Theme.INK2);
        d.setGravity(Gravity.CENTER);
        d.setLineSpacing(dp(3), 1f);
        box.addView(d, Ui.row(0, 8, 0, 0));

        Btn re = new Btn(this, Btn.Kind.PRIMARY, "重新加载", "refresh");
        re.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { reloadMap(); }
        });
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(dp(168), ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(20);
        box.addView(re, rp);
        return box;
    }

    /** 首次加载失败时 getUrl() 可能为空，这时直接重新 loadUrl */
    private void reloadMap() {
        failed = false;
        errorBox.setVisibility(View.GONE);
        String u = web.getUrl();
        if (u == null || u.length() == 0 || "about:blank".equals(u)) web.loadUrl(MAP_URL);
        else web.reload();
    }

    private boolean trusted(Uri u) {
        return WebMapLink.trusted(u);
    }

    private void openExternal(Uri u) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, u)); }
        catch (Exception e) { toast("无法打开链接"); }
    }

    private String guessName(String url, String mime) {
        String name = "promilia-map-" + System.currentTimeMillis();
        if (mime != null && mime.contains("json")) name += ".json";
        else name += ".bin";
        return name;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK_FILE) return;
        Uri[] result = null;
        if (res == RESULT_OK && data != null && data.getData() != null) result = new Uri[]{data.getData()};
        if (pendingChooser != null) { pendingChooser.onReceiveValue(result); pendingChooser = null; }
    }

    @Override protected void onResume() {
        super.onResume();
        MapRuntime rt = MapRuntime.get(this);
        if (syncMode != SYNC_OFF) {
            rt.setSync(true);
            if (syncMode == SYNC_ONLINE) link.start();
        }
    }

    @Override protected void onPause() {
        MapRuntime.get(this).setSync(false);
        if (link != null) link.stop();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (syncMode != SYNC_OFF) { setSyncMode(SYNC_OFF); return; }
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (link != null) link.stop();
        if (web != null) { web.stopLoading(); web.destroy(); }
        super.onDestroy();
    }
}
