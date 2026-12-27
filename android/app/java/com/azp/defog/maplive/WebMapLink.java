package com.azp.defog.maplive;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;

import com.azp.defog.RunLog;
import com.azp.defog.mapnav.DayMarks;
import com.azp.defog.mapnav.Fix;
import com.azp.defog.mapnav.FogMap;
import com.azp.defog.mapnav.MapCal;
import com.azp.defog.mapnav.SiteMap;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Locale;

/**
 * 把 MapRuntime 的数据（位置、迷雾、当天标记）接到一个打开着 promilia.wiki 互动地图的 WebView 上。
 * 游戏内的浮窗小地图 / 全屏地图（经 WebMapHost）和 App 里的互动地图页共用。画图层的脚本在 assets/webmap.js，这里只负责按时喂数据、读状态。
 *
 * 不给网页开任何 Java 接口：状态靠 evaluateJavascript 的返回值拿。只在主线程上用。
 */
public final class WebMapLink {

    public interface Listener {
        /** 跟随状态 / 提示语变了：重画界面 */
        void onWebMapChanged();
    }

    public static final String HOST = "promilia.wiki";
    private static final String BASE = "https://promilia.wiki/interactive-map/index.html";
    private static final long TICK_MS = 500, FOG_MS = 2000, FIND_MS = 15000, LOAD_MS = 10000, RETRY_MS = 20000;

    /** 版面：AS_IS = 不动网页（App 里的互动地图页）；FULL = 筛选栏变抽屉；MINI = 只留地图（浮窗小地图） */
    public static final String AS_IS = "", FULL = "full", MINI = "mini";

    private static final String TAG = "星图";

    private static String script;

    private final Context app;
    private final WebView web;
    private final MapRuntime rt;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private boolean running, ready, failed, follow = true, peek;
    private String site = "";            // 上次让网页打开的地图编号
    private String state = "", note = "";
    private long loadAt, readyAt;
    private boolean goOnFix = true;      // 第一次拿到位置时放大到角色附近
    // 上次发给网页的内容；网页重载后清空
    private String fogKey, marksKey;
    private long lastFogAt;
    private volatile boolean fogBusy;
    private String view = AS_IS;
    private boolean side, sideFound;     // 筛选栏展开着 / 网页里找到了筛选栏
    private int sidePad, zoomOff;        // 筛选栏顶上让开多少像素（小地图圆孔）；小窗在默认缩放上再加几级
    private int gen;                     // 每次重载 / 停止加一，过期的回调不算

    public WebMapLink(Context c, WebView web, Listener l) {
        app = c.getApplicationContext();
        this.web = web;
        this.listener = l;
        rt = MapRuntime.get(app);
    }

    public static String urlFor(SiteMap s) { return s == null ? BASE : BASE + "?map=" + s.siteId; }

    /** 只有星原档案室自己的 https 页面能在内嵌网页里打开 */
    public static boolean trusted(Uri u) {
        if (u == null) return false;
        String h = u.getHost();
        return "https".equals(u.getScheme()) && h != null && (h.equals(HOST) || h.endsWith("." + HOST));
    }

    @SuppressLint("SetJavaScriptEnabled")
    public static void secure(WebSettings s) {
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadsImagesAutomatically(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSafeBrowsingEnabled(true);
    }

    // ------------------------------------------------------------ 开关

    public boolean running() { return running; }

    public void start() {
        if (running) return;
        running = true;
        if (failed || "other".equals(state)) site = "";
        goOnFix = true;
        follow = true;
        main.post(tick);
    }

    /** 停止喂数据，并把加进网页的图层收掉 */
    public void stop() {
        if (!running) return;
        running = false;
        gen++;
        main.removeCallbacks(tick);
        forget();
        eval("if(window.__azp)window.__azp.off();");
    }

    private void forget() { fogKey = marksKey = null; lastFogAt = 0; }

    // ---- WebViewClient 转过来的三件事

    public void onPageStarted() { gen++; ready = false; failed = false; loadAt = SystemClock.elapsedRealtime(); forget(); }

    public void onPageFinished() { if (!ready) { ready = true; readyAt = SystemClock.elapsedRealtime(); state = ""; } }

    public void onPageFailed() { failed = true; setNote("网页打不开，检查网络后点「我的位置」重试"); }

    // ------------------------------------------------------------ 版面

    /** 换版面，并回到角色身上 */
    void setView(String v) {
        view = v;
        zoomOff = MINI.equals(v) ? rt.miniZoom() : 0;
        if (running) goMe();
    }

    /** 网页地图已经接上、能看了（没接上时浮窗先画本地底图） */
    public boolean live() { return running && ready && !failed && ("ok".equals(state) || "range".equals(state)); }

    /** 展开 / 收起左侧筛选栏；pad = 顶上让开多少像素 */
    public void setSide(boolean open, int pad) {
        if (side == open && sidePad == pad) return;
        side = open; sidePad = pad;
        kick();
    }

    /** 网页里找到筛选栏没有（没找到时版面保持网页原样） */
    public boolean sideFound() { return sideFound; }

    /** 小窗放大 / 缩小一级，记住 */
    public void zoomBy(int d) {
        int z = Math.max(-3, Math.min(3, zoomOff + d));
        if (z == zoomOff) return;
        zoomOff = z;
        rt.setMiniZoom(z);
        eval("if(window.__azp)window.__azp.zoom(" + d + ");");
        kick();
    }

    // ------------------------------------------------------------ 界面用

    public boolean follow() { return follow; }

    /** 一句提示；正常时是空 */
    public String note() { return note; }

    /** 回到角色并跟随；网页没打开成功 / 在看别的地图时重新打开 */
    public void goMe() {
        follow = true;
        boolean bad = !state.isEmpty() && !"ok".equals(state) && !"range".equals(state);
        if (failed || bad) site = "";
        if (site.isEmpty()) goOnFix = true;
        else eval("if(window.__azp)window.__azp.go();");
        kick();
    }

    public void showAll() {
        follow = false; goOnFix = false;
        eval("if(window.__azp)window.__azp.all();");
        kick();
    }

    /** 暂时只看底图 */
    public void setPeek(boolean b) { peek = b; lastFogAt = 0; kick(); }

    /** 开关迷雾、改筛选之后马上刷新，不等下一拍 */
    public void kick() {
        if (!running) return;
        lastFogAt = 0;
        main.removeCallbacks(tick);
        main.post(tick);
    }

    private void setNote(String s) {
        if (s.equals(note)) return;
        note = s;
        if (listener != null) listener.onWebMapChanged();
    }

    // ------------------------------------------------------------ 每拍

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            try { step(); } catch (Throwable t) { setNote("出错：" + t); }
            main.removeCallbacks(this);
            main.postDelayed(this, TICK_MS);
        }
    };

    private void step() {
        final SiteMap s = SiteMap.of(rt.currentId());
        if (s == null) { setNote(rt.hasMap() ? "联网星图没有这张地图" : "还没有导入地图包，标不了位置"); return; }
        long now = SystemClock.elapsedRealtime();
        if (!s.siteId.equals(site)) {
            site = s.siteId;
            onPageStarted();
            goOnFix = true; state = "";
            setNote("正在打开联网星图…");
            web.loadUrl(urlFor(s));
            return;
        }
        if (failed) {                                // 断网 / 切网络：隔一会儿自己重试
            if (now - loadAt > RETRY_MS) site = "";
            return;
        }
        if (!ready) {
            if (now - loadAt < LOAD_MS) return;      // 有的图片一直加载不完，等久了就直接试
            onPageFinished();
        }
        if (goOnFix && hasFix()) { goOnFix = false; eval("if(window.__azp)window.__azp.go();else window.__azpGo=1;"); }

        Fix f = rt.fix();
        String p = "null";
        if (f != null && f.hasPosition()) p = String.format(Locale.US, "[%.2f,%.2f]", s.lat(f.worldY), s.lng(f.worldX));
        double r = rt.cal() == null ? 0 : s.len(rt.cal().metersToUnits(100));
        String js = String.format(Locale.US, "window.__azp?window.__azp.tick({id:'%s',n:%.0f,p:%s,r:%.2f,span:%.1f,v:'%s',side:%d,pad:%d,off:%d}):'need'",
                s.siteId, s.side, p, r, r * (MINI.equals(view) ? 2.2 : 5), view, side ? 1 : 0, sidePad, zoomOff);
        final int g = gen;
        web.evaluateJavascript(js, new ValueCallback<String>() {
            @Override public void onReceiveValue(String v) { if (running && g == gen) onState(v, s); }
        });
    }

    private boolean hasFix() { Fix f = rt.fix(); return f != null && f.hasPosition(); }

    private void onState(String v, SiteMap s) {
        if (v == null || v.length() < 2 || v.charAt(0) != '"') return;
        v = v.substring(1, v.length() - 1);
        if ("need".equals(v)) { install(); return; }
        String[] p = v.split("\\|", -1);
        if (p.length != 5) return;
        boolean fo = "1".equals(p[1]);
        sideFound = "1".equals(p[4]);
        if (fo != follow) { follow = fo; if (listener != null) listener.onWebMapChanged(); }
        moveTo(p[0]);
        if ("ok".equals(p[0]) || "range".equals(p[0])) {
            if (!s.mapId.equals(rt.currentId())) return;
            marks(p[3], s);
            pushMarks(s);
            pushFog(s);
        }
    }

    /** 状态变化时改提示、记一行日志（真机上接不上网页时靠它判断卡在哪） */
    private void moveTo(String st) {
        if ("nomap".equals(st) || "noL".equals(st)) {
            if (SystemClock.elapsedRealtime() - readyAt < FIND_MS) return;
            setNote("网页里找不到地图，标不了位置（可切回本地底图）");
        } else if ("other".equals(st)) setNote("网页在看别的地图，点「我的位置」回来");
        else if ("range".equals(st)) setNote("位置超出网页地图范围，没有标");
        else setNote(hasFix() ? "" : "等待定位");
        if (st.equals(state)) return;
        state = st;
        if (listener != null) listener.onWebMapChanged();
        final String was = st;
        web.evaluateJavascript("window.__azp?window.__azp.info():(''+typeof window.L)+' '+location.search", new ValueCallback<String>() {
            @Override public void onReceiveValue(String v) { RunLog.i(TAG, "联网星图状态 " + was + "：" + v); }
        });
    }

    private void install() {
        if (script == null) {
            try {
                InputStream in = app.getAssets().open("webmap.js");
                try {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] b = new byte[8192];
                    for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
                    script = new String(o.toByteArray(), "UTF-8");
                } finally { in.close(); }
            } catch (Exception e) { setNote("缺少 webmap.js：" + e); return; }
        }
        final int g = gen;
        web.evaluateJavascript(script, new ValueCallback<String>() {
            @Override public void onReceiveValue(String v) {
                if (!running || g != gen) return;
                if (v != null && v.contains("noL")) { moveTo("noL"); return; }
                forget();
                eval("if(window.__azp&&window.__azpGo){window.__azpGo=0;window.__azp.go();}");
            }
        });
    }

    private void eval(String js) {
        try { web.evaluateJavascript(js, null); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ 图层数据

    /** 网页里长按的点："lat,lng,半径;…"（网站坐标） */
    private void marks(String ev, SiteMap s) {
        if (ev.isEmpty()) return;
        for (String e : ev.split(";")) {
            String[] a = e.split(",");
            if (a.length != 3) continue;
            try {
                double wx = s.worldX(Double.parseDouble(a[1])), wy = s.worldY(Double.parseDouble(a[0]));
                if (Math.abs(wx) > MapCal.WORLD_HALF || Math.abs(wy) > MapCal.WORLD_HALF) continue;
                rt.toggleMark(wx, wy, Double.parseDouble(a[2]) * MapCal.WORLD_SPAN / s.side);
            } catch (NumberFormatException ignored) { }
        }
    }

    private void pushMarks(SiteMap s) {
        DayMarks m = rt.marks();
        String key = m.serialize();
        if (key.equals(marksKey)) return;
        marksKey = key;
        StringBuilder b = new StringBuilder("if(window.__azp)window.__azp.setMarks([");
        for (int i = 0; i < m.size(); i++)
            b.append(i > 0 ? "," : "").append(String.format(Locale.US, "[%.2f,%.2f]", s.lat(m.y(i)), s.lng(m.x(i))));
        eval(b.append("]);").toString());
    }

    /** 迷雾画成 n×n 的半透明 PNG 铺上去；内容没变不重传，压图放后台线程 */
    private void pushFog(final SiteMap s) {
        long now = SystemClock.elapsedRealtime();
        if (fogBusy || now - lastFogAt < FOG_MS) return;
        final FogMap fm = peek ? null : rt.fogForDraw();
        final String key = fm == null ? "off" : fm.cal.id + ":" + fm.dayKey() + ":" + fm.erasedCells(FogMap.Layer.SHOWN);
        lastFogAt = now;
        if (key.equals(fogKey)) return;
        fogKey = key;
        if (fm == null) { eval("if(window.__azp)window.__azp.setFog(null);"); return; }
        if (!fm.cal.id.equals(s.mapId)) { fogKey = null; return; }       // 正在换图
        fogBusy = true;
        final int g = gen;
        new Thread(new Runnable() {
            @Override public void run() {
                String js = null;
                try {
                    int n = fm.n;
                    int[] px = new int[n * n];
                    for (int j = 0; j < n; j++) for (int i = 0; i < n; i++)
                        px[j * n + i] = fm.erasedCell(FogMap.Layer.SHOWN, i, j) ? 0 : 0xBE0A1325;
                    Bitmap b = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
                    ByteArrayOutputStream o = new ByteArrayOutputStream(32768);
                    b.compress(Bitmap.CompressFormat.PNG, 100, o);
                    b.recycle();
                    js = String.format(Locale.US, "if(window.__azp)window.__azp.setFog({n:%.0f,side:%.3f,url:'data:image/png;base64,", s.side, s.len(n * fm.cellUnits))
                            + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP) + "'});";
                } catch (Throwable ignored) { }
                final String out = js;
                main.post(new Runnable() {
                    @Override public void run() {
                        fogBusy = false;
                        if (!running || g != gen) return;
                        if (out == null) fogKey = null; else eval(out);
                    }
                });
            }
        }, "azp-webfog").start();
    }
}
