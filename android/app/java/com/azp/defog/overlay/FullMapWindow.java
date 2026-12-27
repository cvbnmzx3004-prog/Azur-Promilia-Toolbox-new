package com.azp.defog.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.widget.FrameLayout;

import com.azp.defog.maplive.WebMapHost;
import com.azp.defog.maplive.WebMapLink;
import com.azp.defog.mapnav.MiniMapGeometry;

/**
 * 全屏地图窗口：下层是联网星图（和浮窗小地图共用的网页，见 WebMapHost），上层是 FullMapView（本地底图 + 所有按钮）。
 *
 * 透明圆孔：窗口盖住了整个屏幕，截到的画面本来全是我们自己的地图，定位只能暂停——这就是「跟随不动」的一半原因。
 * 现在在游戏小地图的位置挖一个透明的圆，截屏时那里仍是游戏的小地图，定位不中断。
 * 圆孔半径 66u：定位实际采样到 61u（MiniView.R）；三段实录 202 帧把圆孔以外全涂掉重跑，结果和原画面逐帧一致。
 */
final class FullMapWindow extends FrameLayout {

    static final float HOLE_R = 66f;

    private static final String SP = "azp_map", KEY_WEB = "full_web";

    private final Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] loc = new int[2];
    private final int screenH;
    private final FullMapView view;
    private final WebMapHost host;
    private boolean online;
    private int barH;

    FullMapWindow(Context c, int screenH, Runnable onBack) {
        super(c);
        this.screenH = screenH;
        clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(0x99FFD46B);
        host = WebMapHost.get(c);
        view = new FullMapView(c, onBack, this);
        addView(view, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        if (c.getSharedPreferences(SP, Context.MODE_PRIVATE).getBoolean(KEY_WEB, true)) setOnline(true);
    }

    // ---- 圆孔（窗口坐标）

    private float u() { return screenH / 720f; }
    float holeX() { getLocationOnScreen(loc); return (float) MiniMapGeometry.DEFAULT.cx * u() - loc[0]; }
    float holeY() { getLocationOnScreen(loc); return (float) MiniMapGeometry.DEFAULT.cy * u() - loc[1]; }
    float holeR() { return HOLE_R * u(); }

    @Override protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        float x = holeX(), y = holeY(), r = holeR();
        c.drawCircle(x, y, r, clear);
        ring.setStrokeWidth(2f * u());
        c.drawCircle(x, y, r + 1.5f * u(), ring);      // 画在圆孔外侧，不进采样范围
    }

    // ---- 本地 / 联网

    boolean online() { return online && host.link(this) != null; }

    /** 只有 online() 时才有（网页进程被系统结束后也没有，界面自动退回本地底图） */
    WebMapLink link() { return online ? host.link(this) : null; }

    void setOnline(boolean b) {
        if (online() == b) return;
        if (b) {
            boolean ok = host.show(this, this, 0, webParams(), WebMapLink.FULL, new WebMapLink.Listener() {
                @Override public void onWebMapChanged() { view.invalidate(); }
            });
            if (!ok) { online = false; view.toast("系统网页组件（WebView）用不了，联网星图打不开"); return; }
        } else host.hide(this);
        online = b;
        getContext().getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putBoolean(KEY_WEB, b).apply();
        view.invalidate();
    }

    private LayoutParams webParams() {
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        lp.topMargin = barH;
        return lp;
    }

    /** 顶栏高度变了（刘海 / 系统栏）：网页从顶栏下面开始，网页自己的按钮才不会被挡住 */
    void setBarHeight(int h) {
        if (h == barH) return;
        barH = h;
        if (online()) host.show(this, this, 0, webParams(), WebMapLink.FULL, null);     // 已经接着：只改位置
    }

    /** 小地图圆孔伸到顶栏下面多少像素：筛选栏的内容要让开这一截 */
    int holeBelowBar() { return Math.max(0, Math.round(holeY() + holeR() - barH + 4 * u())); }

    /** 窗口移除之后调：网页让给浮窗小地图 */
    void destroy() {
        host.hide(this);
        online = false;
    }
}
