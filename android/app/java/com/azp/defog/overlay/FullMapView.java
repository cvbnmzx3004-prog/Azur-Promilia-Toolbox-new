package com.azp.defog.overlay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.DisplayCutout;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.widget.Toast;

import com.azp.defog.maplive.MapRuntime;
import com.azp.defog.maplive.WebMapLink;
import com.azp.defog.mapnav.DayMarks;
import com.azp.defog.mapnav.DayRoll;
import com.azp.defog.mapnav.Fix;
import com.azp.defog.mapnav.FogMap;
import com.azp.defog.mapnav.MapCal;
import com.azp.defog.mapnav.MapPack;
import com.azp.defog.mapnav.Plane;
import com.azp.defog.mapnav.ViewXform;

import java.util.ArrayList;
import java.util.List;

/**
 * 浮窗展开成的全屏地图的界面层：顶栏、菜单，以及「本地底图」模式下的整张地图（底图 + 迷雾层 + 你的位置）。
 *
 * 联网星图（默认）：底图是下层的网页（见 FullMapWindow），这个 View 只画顶栏和面板，没点到按钮的触摸让给网页；
 *   网页左侧的筛选栏收成抽屉，用顶栏的「☰ 筛选栏」展开 / 收起；位置、迷雾、当天标记由 WebMapLink 画进网页。
 * 本地底图：用来看整张图的迷雾擦除进度，不联网。底图和迷雾各是一张位图，用 Canvas 的矩阵一次画出来（GPU），
 *   迷雾位图是「一格一个像素」的小图，放大时由双线性插值出柔边。单指拖动、双指缩放，长按标记当天特殊奇波。
 * 窗口在游戏小地图的位置留了透明圆孔，定位不中断，所以顶栏从圆孔右边开始排。
 */
final class FullMapView extends View {

    // 点击的去向
    private static final int A_BACK = 1, A_ME = 2, A_ALL = 3, A_SIDE = 4, A_FOGMENU = 5, A_TITLE = 6,
            A_MENU_FOG = 10, A_MENU_PEEK = 11, A_MENU_RESET = 12, A_MENU_POLICY = 13,
            A_ROLL_FRESH = 20, A_ROLL_KEEP = 21,
            A_YES = 40, A_NO = 41, A_NET = 60, A_SWALLOW = 99;

    private static final class Hit {
        final RectF r = new RectF();
        int id;
    }

    private final Context ctx;
    private final MapRuntime rt;
    private final Runnable onBack;
    private final FullMapWindow win;
    private final float d;
    private final int slop;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final ViewXform vx = new ViewXform();
    private final ArrayList<Hit> hits = new ArrayList<Hit>();

    // 画笔
    private final Paint pImg = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF rect2 = new RectF();

    // 位图
    private Bitmap baseBmp, fogBmp;
    private int[] fogPx;
    private int fogN;
    private String builtId = "";
    private int[] builtPx;
    private int fogVer = -1;
    private boolean sized;
    private boolean follow;              // 本地底图跟随角色；拖动后关掉
    private DayMarks seenMarks;

    // 界面状态
    private boolean peek;                // 暂时只看底图（不画迷雾），每次打开都是 false
    private boolean menuOpen, confirmOpen;
    private boolean sideOpen;            // 联网星图的筛选栏展开着；每次打开全屏都先收起，把地方留给地图
    private boolean switching;
    private int lastVer = -1;

    // 刘海 / 挖孔 / 系统栏占掉的边（像素）：按钮和面板都往里缩，别被挡住
    private float iL, iT, iR, iB;

    // 手势
    private float downX, downY, lastX, lastY, lastDist, lastMidX, lastMidY;
    private boolean moved, pinch;

    FullMapView(Context c, Runnable onBack, FullMapWindow win) {
        super(c);
        this.ctx = c;
        this.onBack = onBack;
        this.win = win;
        this.rt = MapRuntime.get(c);
        this.d = c.getResources().getDisplayMetrics().density;
        this.slop = ViewConfiguration.get(c).getScaledTouchSlop();
        pFill.setStyle(Paint.Style.FILL);
        pStroke.setStyle(Paint.Style.STROKE);
        pText.setTypeface(Typeface.DEFAULT);
    }

    private float dp(float v) { return v * d; }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets in) {
        float l = 0, t = 0, r = 0, b = 0;
        try {
            l = in.getSystemWindowInsetLeft();
            t = in.getSystemWindowInsetTop();
            r = in.getSystemWindowInsetRight();
            b = in.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 28) {
                DisplayCutout dc = in.getDisplayCutout();
                if (dc != null) {
                    l = Math.max(l, dc.getSafeInsetLeft());
                    t = Math.max(t, dc.getSafeInsetTop());
                    r = Math.max(r, dc.getSafeInsetRight());
                    b = Math.max(b, dc.getSafeInsetBottom());
                }
            }
        } catch (Throwable ignored) { }
        if (l != iL || t != iT || r != iR || b != iB) {
            iL = l; iT = t; iR = r; iB = b;
            win.setBarHeight(barH());
            invalidate();
        }
        return super.onApplyWindowInsets(in);
    }

    // ------------------------------------------------------------ 生命周期

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try { rt.tick(System.currentTimeMillis()); } catch (Throwable ignored) { }
            if (rt.version() != lastVer || rt.marks() != seenMarks) invalidate();
            ui.postDelayed(this, 500);
        }
    };

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        win.setBarHeight(barH());
        ui.post(tick);
    }

    @Override protected void onDetachedFromWindow() {
        ui.removeCallbacks(tick);
        ui.removeCallbacks(longRun);
        if (baseBmp != null) { baseBmp.recycle(); baseBmp = null; }
        if (fogBmp != null) { fogBmp.recycle(); fogBmp = null; }
        super.onDetachedFromWindow();
    }

    // ------------------------------------------------------------ 位图

    private void ensureBitmaps() {
        String id = rt.currentId();
        int[] px = rt.displayPixels();
        if (baseBmp == null || !id.equals(builtId) || px != builtPx) {
            if (baseBmp != null) baseBmp.recycle();
            baseBmp = null;
            try {
                if (px != null && rt.displayW() > 0 && rt.displayH() > 0) {
                    baseBmp = Bitmap.createBitmap(px, rt.displayW(), rt.displayH(), Bitmap.Config.ARGB_8888);
                } else {
                    Plane p = rt.plane();
                    if (p != null) {
                        // 还没有彩色底图（旧版导入）：用 8 位亮度平面缩到 ≤1024 画灰度图
                        int f = Math.max(1, p.w / 1024);
                        int nw = p.w / f, nh = p.h / f;
                        int[] g = new int[nw * nh];
                        for (int y = 0; y < nh; y++) for (int x = 0; x < nw; x++) {
                            int v = Math.max(0, Math.min(255, Math.round(p.v[(y * f) * p.w + x * f])));
                            g[y * nw + x] = 0xFF000000 | v << 16 | v << 8 | v;
                        }
                        baseBmp = Bitmap.createBitmap(g, nw, nh, Bitmap.Config.ARGB_8888);
                    }
                }
            } catch (Throwable t) {
                baseBmp = null;
            }
            builtId = id;
            builtPx = px;
            fogVer = -1;
        }
        FogMap fm = rt.fog();
        if (fm != null && (fogVer != rt.version() || fogBmp == null)) {
            try {
                if (fogBmp == null || fogN != fm.n) {
                    if (fogBmp != null) fogBmp.recycle();
                    fogN = fm.n;
                    fogBmp = Bitmap.createBitmap(fogN, fogN, Bitmap.Config.ARGB_8888);
                    fogPx = new int[fogN * fogN];
                }
                final int fogColor = 0xFF0A1325, clear = 0x000A1325;
                for (int j = 0; j < fogN; j++) {
                    int o = j * fogN;
                    for (int i = 0; i < fogN; i++) {
                        fogPx[o + i] = fm.erasedCell(FogMap.Layer.SHOWN, i, j) ? clear : (0xBE000000 | (fogColor & 0xFFFFFF));
                    }
                }
                fogBmp.setPixels(fogPx, 0, fogN, 0, 0, fogN, fogN);
            } catch (Throwable t) {
                fogBmp = null;
            }
        }
        fogVer = rt.version();
    }

    // ------------------------------------------------------------ 画

    private Hit hit(RectF r, int id) {
        Hit h = new Hit();
        h.r.set(r);
        h.id = id;
        hits.add(h);
        return h;
    }

    private void text(Canvas c, String s, float x, float y, float sizeDp, int color, boolean bold, Paint.Align al) {
        pText.setTextSize(dp(sizeDp));
        pText.setColor(color);
        pText.setFakeBoldText(bold);
        pText.setTextAlign(al);
        c.drawText(s, x, y, pText);
    }

    private float tw(String s, float sizeDp) {
        pText.setTextSize(dp(sizeDp));
        pText.setFakeBoldText(false);
        return pText.measureText(s);
    }

    private void panel(Canvas c, RectF r, float radiusDp, int fill, int stroke) {
        pFill.setColor(fill);
        c.drawRoundRect(r, dp(radiusDp), dp(radiusDp), pFill);
        if (stroke != 0) {
            pStroke.setColor(stroke);
            pStroke.setStrokeWidth(dp(1));
            c.drawRoundRect(r, dp(radiusDp), dp(radiusDp), pStroke);
        }
    }

    private float btnPad = 26;

    /** 画一个按钮（右边对齐在 rightX），返回它的左边 x。 */
    private float buttonR(Canvas c, String label, float rightX, float top, int id, boolean on) {
        float w = tw(label, 14) + dp(btnPad);
        rect.set(rightX - w, top, rightX, top + dp(40));
        panel(c, rect, 20, on ? 0xFFFFD46B : 0xCC10213A, on ? 0 : 0x66FFFFFF);
        text(c, label, rect.centerX(), rect.centerY() + dp(5), 14, on ? 0xFF2A1F00 : 0xFFFFFFFF, false, Paint.Align.CENTER);
        hit(rect, id);
        return rect.left;
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (!sized || vx.w != w || vx.h != h) {
            vx.setSize(w, h);
            if (!sized) vx.fitAll();
            sized = true;
        }
        hits.clear();
        final boolean net = win.online();
        if (!net) c.drawColor(0xFF0A1325);
        lastVer = rt.version();
        seenMarks = rt.marks();

        if (!rt.hasMap()) {
            text(c, "还没有导入地图包：到工具的「地图」页导入普罗米利亚星图", w / 2f, h / 2f, 16, 0xFFFFFFFF, false, Paint.Align.CENTER);
            topBar(c, w);
            return;
        }
        if (net) {                       // 底图、点位、迷雾、位置都在网页里
            topBar(c, w);
            rollBanner(c, w);
            if (menuOpen) menu(c, w);
            if (confirmOpen) confirm(c, w, h);
            return;
        }
        ensureBitmaps();
        if (follow) {
            Fix f = rt.fix();
            if (f != null && f.hasPosition()) { vx.cx = f.worldX; vx.cy = f.worldY; }
        }

        // 地图：世界坐标 → 屏幕，用矩阵一次画
        c.save();
        c.translate(w / 2f, h / 2f);
        float sc = (float) (1.0 / vx.upp);
        c.scale(sc, sc);
        c.translate((float) -vx.cx, (float) -vx.cy);
        float half = (float) MapCal.WORLD_HALF;
        if (baseBmp != null) {
            rect.set(-half, -half, half, half);
            c.drawBitmap(baseBmp, null, rect, pImg);
        }
        FogMap fm = rt.fogForDraw();
        if (fm != null && !peek && fogBmp != null) {
            float side = (float) (fm.n * fm.cellUnits);
            rect.set(-half, -half, -half + side, -half + side);
            c.drawBitmap(fogBmp, null, rect, pImg);
        }
        c.restore();

        playerAndRing(c);
        drawMarks(c);

        topBar(c, w);
        bottomRight(c, w, h);
        rollBanner(c, w);
        if (menuOpen) menu(c, w);
        if (confirmOpen) confirm(c, w, h);
    }

    private void playerAndRing(Canvas c) {
        Fix f = rt.fix();
        if (f == null || !f.hasPosition()) return;
        float x = (float) vx.sx(f.worldX), y = (float) vx.sy(f.worldY);
        MapCal cal = rt.cal();
        if (cal != null) {
            // 游戏里 100 米内会出现特殊标记
            float rr = (float) (cal.metersToUnits(100) / vx.upp);
            if (rr > dp(14)) {
                pStroke.setColor(0x99FFD46B);
                pStroke.setStrokeWidth(dp(1.5f));
                c.drawCircle(x, y, rr, pStroke);
            }
        }
        pFill.setColor(0xFF0A1325);
        c.drawCircle(x, y, dp(11), pFill);
        pFill.setColor(0xFFFFD46B);
        c.drawCircle(x, y, dp(8), pFill);
        pStroke.setColor(0xFFFFFFFF);
        pStroke.setStrokeWidth(dp(2));
        c.drawCircle(x, y, dp(8), pStroke);
    }

    /** 当天手动标记的特殊奇波：红圈 */
    private void drawMarks(Canvas c) {
        DayMarks m = rt.marks();
        for (int i = 0; i < m.size(); i++) {
            float x = (float) vx.sx(m.x(i)), y = (float) vx.sy(m.y(i));
            pFill.setColor(0x4DFF4D6D);
            c.drawCircle(x, y, dp(12), pFill);
            pStroke.setColor(0xFFFF4D6D);
            pStroke.setStrokeWidth(dp(3));
            c.drawCircle(x, y, dp(12), pStroke);
        }
    }

    private int barH() { return Math.round(dp(56) + iT); }

    private void topBar(Canvas c, int w) {
        final WebMapLink link = win.link();
        final boolean net = link != null;
        float barH = barH();
        rect.set(0, 0, w, barH);
        pFill.setColor(net ? 0xFF081020 : 0x99081020);
        c.drawRect(rect, pFill);
        hit(rect, A_SWALLOW);

        // 小地图的透明圆孔在左上角：按钮从它右边开始
        float hx = win.holeX(), hr = win.holeR();
        rect.set(hx - hr, win.holeY() - hr, hx + hr, win.holeY() + hr);
        hit(rect, A_SWALLOW);
        float x = Math.max(dp(8) + iL, hx + hr + dp(8));
        float bw = tw("← 返回", 15) + dp(28);
        rect.set(x, dp(8) + iT, x + bw, dp(48) + iT);
        panel(c, rect, 20, 0xFFFFD46B, 0);
        text(c, "← 返回", rect.centerX(), rect.centerY() + dp(5), 15, 0xFF2A1F00, true, Paint.Align.CENTER);
        hit(rect, A_BACK);

        // 右边的按钮（从右往左）
        float rx = w - dp(8) - iR;
        final boolean tight = w - iL - iR < dp(740);        // 16:9 之类的窄屏：字少一点，给地图名留位置
        btnPad = tight ? 18 : 26;
        rx = buttonR(c, !rt.fogOn() ? (tight ? "雾关 ▼" : "迷雾(关) ▼") : "迷雾 ▼", rx, dp(8) + iT, A_FOGMENU, menuOpen) - dp(6);
        rx = buttonR(c, "全图", rx, dp(8) + iT, A_ALL, false) - dp(6);
        rx = buttonR(c, tight ? "跟随" : "我的位置", rx, dp(8) + iT, A_ME, net ? link.follow() : follow) - dp(6);
        rx = buttonR(c, net ? (tight ? "本地" : "本地底图") : tight ? "联网" : "联网星图", rx, dp(8) + iT, A_NET, false) - dp(6);

        // 联网星图：左侧筛选栏的开关，紧挨「返回」（抽屉就从它下面拉出来）
        if (net) {
            link.setSide(sideOpen, win.holeBelowBar());
            String sl = tight ? "☰ 筛选" : sideOpen ? "☰ 收起筛选栏" : "☰ 筛选栏";
            float sw = tw(sl, 14) + dp(btnPad), sx = x + bw + dp(8);
            buttonR(c, sl, sx + sw, dp(8) + iT, A_SIDE, sideOpen);
            bw = sx + sw - x;
        }

        // 标题：地图名（有多张地图时点一下切换）
        float tx = x + bw + dp(12);
        float avail = rx - tx;
        List<MapPack.Meta> metas = rt.metas();
        String title = rt.mapTitle() + (metas != null && metas.size() > 1 ? " ▶" : "");
        if (switching) title = "切换中…";
        if (avail > dp(60)) {
            String shown = title;
            while (shown.length() > 2 && tw(shown, 16) > avail) shown = shown.substring(0, shown.length() - 1);
            text(c, shown, tx, dp(26) + iT, 16, 0xFFFFFFFF, true, Paint.Align.LEFT);
            String st = !net ? rt.statusText() : link.note().isEmpty() ? rt.statusText() + " · 数据 promilia.wiki（CC BY-NC 4.0）" : link.note();
            while (st.length() > 2 && tw(st, 11) > avail) st = st.substring(0, st.length() - 1);
            text(c, st, tx, dp(44) + iT, 11, 0xCCFFFFFF, false, Paint.Align.LEFT);
            if (metas != null && metas.size() > 1) {
                rect.set(tx - dp(4), dp(4) + iT, Math.min(rx, tx + tw(title, 16) + dp(8)), dp(34) + iT);
                hit(rect, A_TITLE);
            }
        }
    }

    private void bottomRight(Canvas c, int w, int h) {
        // 右下角：迷雾状态 + 署名
        String f = rt.fogText();
        float rightX = w - dp(10) - iR;
        if (f.length() > 0) text(c, f, rightX, h - dp(26) - iB, 11, 0xCCFFFFFF, false, Paint.Align.RIGHT);
        text(c, "底图：本机导入（仅供个人使用）· 点位请看联网星图", rightX, h - dp(10) - iB, 10, 0x88FFFFFF, false, Paint.Align.RIGHT);
    }

    private ArrayList<String> wrap(String s, float sizeDp, float maxW) {
        ArrayList<String> out = new ArrayList<String>();
        pText.setTextSize(dp(sizeDp));
        pText.setFakeBoldText(false);
        for (String para : s.split("\n")) {
            String rest = para;
            if (rest.length() == 0) { out.add(""); continue; }
            while (rest.length() > 0) {
                int k = pText.breakText(rest, true, maxW, null);
                if (k <= 0) k = 1;
                out.add(rest.substring(0, k));
                rest = rest.substring(k);
            }
        }
        return out;
    }

    private void rollBanner(Canvas c, int w) {
        if (!rt.rollPending()) return;
        String msg = "新的一天了，迷雾要换新吗？";
        float bw = dp(14) + tw(msg, 14) + dp(12) + dp(74) + dp(8) + dp(74) + dp(10);
        float left = (w - bw) / 2f, top = dp(62) + iT;
        rect.set(left, top, left + bw, top + dp(48));
        panel(c, rect, 24, 0xEE10213A, 0xAAFFD46B);
        hit(rect, A_SWALLOW);
        text(c, msg, left + dp(16), top + dp(29), 14, 0xFFFFFFFF, false, Paint.Align.LEFT);
        float x = left + dp(16) + tw(msg, 14) + dp(12);
        rect2.set(x, top + dp(7), x + dp(74), top + dp(41));
        panel(c, rect2, 17, 0xFFFFD46B, 0);
        text(c, "换新", rect2.centerX(), rect2.centerY() + dp(5), 14, 0xFF2A1F00, true, Paint.Align.CENTER);
        hit(rect2, A_ROLL_FRESH);
        x += dp(82);
        rect2.set(x, top + dp(7), x + dp(74), top + dp(41));
        panel(c, rect2, 17, 0x33FFFFFF, 0x66FFFFFF);
        text(c, "保留", rect2.centerX(), rect2.centerY() + dp(5), 14, 0xFFFFFFFF, false, Paint.Align.CENTER);
        hit(rect2, A_ROLL_KEEP);
    }

    // —— 迷雾菜单

    private void menu(Canvas c, int w) {
        String[] items = {
                rt.fogOn() ? "迷雾层：开（点一下关闭，暂停记录）" : "迷雾层：关（点一下开启）",
                peek ? "盖回迷雾" : "暂时只看底图（不影响记录）",
                "换新迷雾…（清空这张地图的迷雾）",
                "换日时：" + DayRoll.NAMES[rt.rollPolicy()] + "（" + DayRoll.HINTS[rt.rollPolicy()] + "，点一下切换）"
        };
        int[] ids = {A_MENU_FOG, A_MENU_PEEK, A_MENU_RESET, A_MENU_POLICY};
        float mw = 0;
        for (String s : items) mw = Math.max(mw, tw(s, 14));
        mw += dp(32);
        mw = Math.min(mw, w - dp(16));
        float rowH = dp(46);
        float right = w - dp(8) - iR;
        float left = Math.max(dp(8), right - mw);
        float top = dp(52) + iT;
        rect.set(left, top, right, top + items.length * rowH + dp(8));
        panel(c, rect, 14, 0xF2081020, 0x88FFFFFF);
        hit(rect, A_SWALLOW);
        for (int i = 0; i < items.length; i++) {
            rect2.set(left, top + dp(4) + i * rowH, right, top + dp(4) + (i + 1) * rowH);
            boolean dim = i == 1 && !rt.fogOn();
            text(c, items[i], left + dp(16), rect2.centerY() + dp(5), 14, dim ? 0x66FFFFFF : 0xFFFFFFFF, false, Paint.Align.LEFT);
            if (!dim) hit(rect2, ids[i]);
        }
    }

    private void confirm(Canvas c, int w, int h) {
        pFill.setColor(0x99000000);
        rect.set(0, 0, w, h);
        c.drawRect(rect, pFill);
        hit(rect, A_SWALLOW);
        float bw = Math.min(dp(380), w - dp(32)), bh = dp(190);
        float left = (w - bw) / 2f, top = (h - bh) / 2f;
        rect.set(left, top, left + bw, top + bh);
        panel(c, rect, 20, 0xFF10213A, 0xAAFFD46B);
        hit(rect, A_SWALLOW);
        text(c, "换新迷雾？", left + dp(20), top + dp(38), 18, 0xFFFFFFFF, true, Paint.Align.LEFT);
        ArrayList<String> ls = wrap(rt.mapTitle() + " 已经擦出来的迷雾会全部清空，从现在开始重新记。清空后不能恢复；别的地图的迷雾不受影响。", 13.5f, bw - dp(40));
        for (int i = 0; i < ls.size() && i < 4; i++) text(c, ls.get(i), left + dp(20), top + dp(64) + i * dp(20), 13.5f, 0xDDFFFFFF, false, Paint.Align.LEFT);
        float by = top + bh - dp(58);
        rect2.set(left + dp(20), by, left + bw / 2f - dp(6), by + dp(42));
        panel(c, rect2, 21, 0x33FFFFFF, 0x66FFFFFF);
        text(c, "取消", rect2.centerX(), rect2.centerY() + dp(5), 15, 0xFFFFFFFF, false, Paint.Align.CENTER);
        hit(rect2, A_NO);
        rect2.set(left + bw / 2f + dp(6), by, left + bw - dp(20), by + dp(42));
        panel(c, rect2, 21, 0xFFFFD46B, 0);
        text(c, "换新", rect2.centerX(), rect2.centerY() + dp(5), 15, 0xFF2A1F00, true, Paint.Align.CENTER);
        hit(rect2, A_YES);
    }

    // ------------------------------------------------------------ 手势

    @Override public boolean onTouchEvent(MotionEvent e) {
        int act = e.getActionMasked();
        switch (act) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                if (win.online() && !menuOpen && !confirmOpen && find(downX, downY) == null) return false;   // 让给网页
                longFired = false;
                ui.removeCallbacks(longRun);
                if (!win.online() && !menuOpen && !confirmOpen && rt.hasMap() && find(downX, downY) == null) ui.postDelayed(longRun, 550);
                moved = false;
                pinch = false;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                ui.removeCallbacks(longRun);
                if (!confirmOpen && e.getPointerCount() >= 2) {
                    pinch = true;
                    moved = true;
                    lastDist = dist(e);
                    lastMidX = (e.getX(0) + e.getX(1)) / 2f;
                    lastMidY = (e.getY(0) + e.getY(1)) / 2f;
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pinch && e.getPointerCount() >= 2) {
                    float dd = dist(e);
                    float mx = (e.getX(0) + e.getX(1)) / 2f, my = (e.getY(0) + e.getY(1)) / 2f;
                    if (lastDist > 10 && dd > 10) vx.zoomAt(mx, my, dd / lastDist);
                    vx.panBy(mx - lastMidX, my - lastMidY);
                    lastDist = dd; lastMidX = mx; lastMidY = my;
                    invalidate();
                } else if (e.getPointerCount() == 1) {
                    float x = e.getX(), y = e.getY();
                    if (!moved && Math.hypot(x - downX, y - downY) > slop) { moved = true; ui.removeCallbacks(longRun); }
                    if (moved && !confirmOpen) {
                        if (!win.online()) { vx.panBy(x - lastX, y - lastY); follow = false; }
                        invalidate();
                    }
                    lastX = x; lastY = y;
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP: {
                int left = e.getActionIndex() == 0 ? 1 : 0;
                if (e.getPointerCount() - 1 >= 2) {
                    lastDist = dist(e);
                } else {
                    pinch = false;
                    if (left < e.getPointerCount()) { lastX = e.getX(left); lastY = e.getY(left); }
                    moved = true;
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                ui.removeCallbacks(longRun);
                if (!moved && !longFired) tap(e.getX(), e.getY());
                return true;
            case MotionEvent.ACTION_CANCEL:
                ui.removeCallbacks(longRun);
                pinch = false;
                return true;
            default:
                return true;
        }
    }

    private float dist(MotionEvent e) {
        float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private boolean longFired;

    /** 长按本地底图：标记 / 取消当天的特殊奇波（联网星图上的长按由网页脚本报上来，见 WebMapLink） */
    private final Runnable longRun = new Runnable() {
        @Override public void run() {
            longFired = true;
            int r = rt.toggleMark(vx.wx(downX), vx.wy(downY), dp(22) * vx.upp);
            toast(r > 0 ? "已标记（明天 04:00 清除，再长按一次取消）" : r < 0 ? "已取消标记" : "最多标 " + DayMarks.MAX + " 个");
            invalidate();
        }
    };

    private void linkKick() { WebMapLink l = win.link(); if (l != null) l.kick(); }

    private Hit find(float x, float y) {
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit h = hits.get(i);
            if (h.r.contains(x, y)) return h;
        }
        return null;
    }

    private void tap(float x, float y) {
        Hit h = find(x, y);
        if (confirmOpen) {
            if (h != null && h.id == A_YES) { confirmOpen = false; rt.resetFog(); linkKick(); toast("已换新迷雾"); }
            else if (h != null && h.id == A_NO) confirmOpen = false;
            invalidate();
            return;
        }
        if (menuOpen) {
            boolean item = h != null && h.id >= A_MENU_FOG && h.id <= A_MENU_POLICY;
            if (!item) { menuOpen = false; invalidate(); return; }
        }
        if (h == null) {
            invalidate();
            return;
        }
        switch (h.id) {
            case A_BACK: if (onBack != null) onBack.run(); return;
            case A_ME: goMe(); break;
            case A_NET: menuOpen = false; win.setOnline(!win.online()); break;
            case A_ALL:
                follow = false;
                if (win.online()) win.link().showAll(); else vx.fitAll();
                break;
            case A_SIDE:
                menuOpen = false;
                if (!sideOpen && win.online() && !win.link().sideFound()) {
                    toast(win.link().live() ? "没认出网页的筛选栏，保持网页原来的样子" : "网页还没加载好，稍等一下");
                    break;
                }
                sideOpen = !sideOpen;
                break;
            case A_FOGMENU: menuOpen = !menuOpen; break;
            case A_TITLE: cycleMap(); break;
            case A_MENU_FOG: rt.setFogOn(!rt.fogOn()); menuOpen = false; linkKick(); break;
            case A_MENU_PEEK:
                peek = !peek; menuOpen = false;
                if (win.online()) win.link().setPeek(peek);
                break;
            case A_MENU_RESET: menuOpen = false; confirmOpen = true; break;
            case A_MENU_POLICY: rt.setRollPolicy((rt.rollPolicy() + 1) % 3); break;
            case A_ROLL_FRESH: rt.resolveRoll(true); toast("已换新迷雾"); break;
            case A_ROLL_KEEP: rt.resolveRoll(false); toast("已保留现在的迷雾"); break;
            default: break;   // A_SWALLOW：吃掉这一下，不让它点到下面的地图
        }
        invalidate();
    }

    private void goMe() {
        if (win.online()) { win.link().goMe(); return; }
        Fix f = rt.fix();
        if (f == null || !f.hasPosition()) { toast("还没有定位到你的位置"); return; }
        vx.fitSpan(f.worldX, f.worldY, 2800);
        follow = true;
    }

    private void cycleMap() {
        if (switching) return;
        List<MapPack.Meta> metas = rt.metas();
        if (metas == null || metas.size() < 2) return;
        int cur = -1;
        for (int i = 0; i < metas.size(); i++) if (metas.get(i).id.equals(rt.currentId())) cur = i;
        final String next = metas.get((cur + 1) % metas.size()).id;
        switching = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try { rt.switchMap(next); } catch (Throwable ignored) { }
                ui.post(new Runnable() {
                    @Override public void run() {
                        switching = false;
                        follow = false;
                        vx.fitAll();
                        linkKick();
                        invalidate();
                    }
                });
            }
        }).start();
    }

    void toast(String s) {
        try { Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) { }
    }
}
