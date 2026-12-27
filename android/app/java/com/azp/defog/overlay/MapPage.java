package com.azp.defog.overlay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.widget.FrameLayout;

import com.azp.defog.mapnav.Fix;
import com.azp.defog.mapnav.FogMap;
import com.azp.defog.mapnav.MapDraw;
import com.azp.defog.maplive.MapRuntime;
import com.azp.defog.maplive.WebMapHost;
import com.azp.defog.maplive.WebMapLink;

/**
 * 浮窗面板第二页「地图」：联网星图（带网站上勾选的点位）+ 迷雾 + 玩家位置，始终跟随玩家。
 * 网页和全屏地图是同一个（WebMapHost），在全屏里勾的筛选这里直接看得到。
 * 网页还没接上 / 没网 / 系统网页组件用不了时，自动改画本地底图（本机导入的地图包），接上后再换回来。
 * 点一下地图区域 = 展开成全屏地图；右下角 ＋ / － 调联网星图的缩放。
 */
public final class MapPage extends HudPage {

    private static final float FOOT = 30f;
    private static final float CTA_Y = 110, CTA_H = 36;
    private static final long CTA_BUSY_MS = 6000;

    private final Context app;
    private final MapRuntime rt;
    private volatile long ctaBusyUntil;

    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pImg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private Bitmap bmp;
    private int[] px;
    private int pw, ph;
    private int lastVer = -1;
    private long lastFrameAt;
    private float lastMapH = 120;
    private final float[] hole = {1, 0, HudGeometry.PANEL_W - 1, 120};
    private final WebMapHost host;
    private boolean shown;
    private final WebMapLink.Listener webChanged = new WebMapLink.Listener() {
        @Override public void onWebMapChanged() { if (box != null) for (int i = 0; i < box.getChildCount(); i++) box.getChildAt(i).invalidate(); }
    };

    public MapPage(Context c) {
        app = c.getApplicationContext();
        rt = MapRuntime.get(c);
        host = WebMapHost.get(c);
        pText.setTypeface(Typeface.DEFAULT);
        pImg.setFilterBitmap(true);
    }

    @Override public String title() { return "地图"; }

    @Override public int dot() {
        if (!rt.hasMap()) return HudData.DOT_NONE;
        Fix f = rt.fix();
        if (f == null) return HudData.DOT_NONE;
        if (f.state == Fix.State.TRACKING) return (f.note != null && f.note.startsWith("推算")) ? HudData.DOT_ESTIMATE : HudData.DOT_FRESH;
        if (f.state == Fix.State.SEARCHING) return HudData.DOT_ESTIMATE;
        return HudData.DOT_NONE;
    }

    @Override public void onShow() { shown = true; rt.setViewing(true); showWeb(); }

    @Override public void onHide() { shown = false; host.hide(this); rt.setViewing(false); rt.flush(); }

    @Override public void tick(long now) {
        rt.tick(now);
        if (shown && !FloatHud.fullMapOpen() && host.link(this) == null) showWeb();      // 网页进程被系统结束过：过一会儿重新接
    }

    /** 把联网星图垫到面板最底层、地图区域的位置 */
    private void showWeb() {
        if (box == null || !rt.hasMap()) return;
        float k = boxScale;
        int l = Math.round(hole[0] * k), t = Math.round((HudPanelView.HEADER + hole[1]) * k);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(hole[2] * k) - l, Math.round((HudPanelView.HEADER + mapH(HudGeometry.PANEL_H - HudPanelView.HEADER)) * k) - t);
        lp.leftMargin = l; lp.topMargin = t;
        host.show(this, box, 0, lp, WebMapLink.MINI, webChanged);
    }

    private static int mapH(float h) { return (int) Math.max(20, h - FOOT); }

    private boolean live() { WebMapLink l = host.link(this); return l != null && l.live(); }

    @Override public float[] hole() {
        if (!rt.hasMap() || !live()) return null;
        hole[3] = lastMapH;
        return hole;
    }

    @Override public void draw(Canvas c, float w, float h, long now) {
        float x0 = 10, x1 = w - 10;
        if (!rt.hasMap()) {
            pText.setTypeface(Typeface.DEFAULT);
            pText.setTextSize(16);
            pText.setColor(HudStyle.INK2);
            c.drawText("还没有导入地图包", x0, 50, pText);
            pText.setTextSize(12);
            pText.setColor(HudStyle.INK3);
            c.drawText("游戏内浮窗 → 设置 → 地图包", x0, 74, pText);
            c.drawText("把桌面工具的 zip 放进", x0, 96, pText);
            c.drawText("/sdcard/反虚化备份/地图/ 再扫描", x0, 114, pText);
            return;
        }
        int mapH = mapH(h);
        lastMapH = mapH;
        final boolean live = live();
        if (!live) drawLocal(c, w, mapH, now);
        // 右上角「大地图校准」小按钮：游戏里打开冒险地图后点它，用大地图给位置做一次锚定
        rect.set(w - 96, 4, w - 6, 30);
        pFill.setColor(0xD91B2B48);
        c.drawRoundRect(rect, 12, 12, pFill);
        pText.setTypeface(Typeface.DEFAULT_BOLD);
        pText.setTextSize(12);
        pText.setColor(rt.calibrating() ? HudStyle.INK3 : HudStyle.GOLD);
        String cal = rt.calibrating() ? "校准中…" : "大地图校准";
        c.drawText(cal, w - 96 + (90 - pText.measureText(cal)) / 2f, 22, pText);

        // 校准结果：按钮下面显示 8 秒（以前只有「校准中…」，成没成看不到）
        String brief = rt.calBrief();
        if (brief.length() > 0) {
            pText.setTypeface(Typeface.DEFAULT);
            pText.setTextSize(11);
            while (brief.length() > 2 && pText.measureText(brief) > w - 20) brief = brief.substring(0, brief.length() - 1);
            float bw = pText.measureText(brief) + 12;
            rect.set(w - 6 - bw, 34, w - 6, 52);
            pFill.setColor(0xE61B2B48);
            c.drawRoundRect(rect, 8, 8, pFill);
            pText.setColor(HudStyle.INK);
            c.drawText(brief, w - bw, 47, pText);
        }

        // 小提示：点地图展开；新的一天等你选
        pText.setTypeface(Typeface.DEFAULT);
        pText.setTextSize(9);
        if (rt.rollPending()) {
            pText.setColor(HudStyle.GOLD);
            c.drawText("新的一天 · 点地图选迷雾", x0, 14, pText);
        } else {
            pText.setColor(0xB3FFFFFF);
            WebMapLink l = host.link(this);
            String tip = live ? "点地图 → 全屏 / 筛选" : l == null ? "本地底图（网页组件用不了）" : l.note().isEmpty() ? "正在接联网星图，先看本地底图" : l.note();
            while (tip.length() > 2 && pText.measureText(tip) > w - 20) tip = tip.substring(0, tip.length() - 1);
            pFill.setColor(0x99081020);
            rect.set(x0 - 4, mapH - 15, x0 + pText.measureText(tip) + 4, mapH - 2);
            c.drawRoundRect(rect, 5, 5, pFill);
            c.drawText(tip, x0, mapH - 5, pText);
        }

        if (live) {
            zoomBtn(c, w, mapH - 60, "＋");
            zoomBtn(c, w, mapH - 30, "－");
        }

        // 状态行 + 署名
        pText.setTypeface(Typeface.DEFAULT);
        pText.setTextSize(11);
        pText.setColor(HudStyle.INK);
        String st = rt.mapTitle() + " · " + rt.statusText();
        c.drawText(st, x0, h - 15, pText);
        pText.setTextSize(8);
        pText.setColor(HudStyle.INK3);
        c.drawText(live ? "联网星图：promilia.wiki（CC BY-NC 4.0）" : "底图：本机导入（仅供个人使用）", x0, h - 3, pText);

        if (!FloatHud.monitorOn()) drawCta(c, x0, x1, now);
    }

    private void zoomBtn(Canvas c, float w, float top, String s) {
        rect.set(w - 32, top, w - 6, top + 26);
        pFill.setColor(0xD91B2B48);
        c.drawRoundRect(rect, 8, 8, pFill);
        pText.setTypeface(Typeface.DEFAULT_BOLD);
        pText.setTextSize(17);
        pText.setColor(HudStyle.INK);
        c.drawText(s, w - 19 - pText.measureText(s) / 2f, top + 19, pText);
    }

    /** 联网星图没接上时画本地底图 + 迷雾 */
    private void drawLocal(Canvas c, float w, int mapH, long now) {
        int nw = (int) w * 2, nh = mapH * 2;
        if (bmp == null || pw != nw || ph != nh) {
            pw = nw; ph = nh;
            px = new int[pw * ph];
            bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
        }
        boolean draw = true;
        // 内容一样就不重算（定位没变、迷雾没变、地图没换）。version 在每次 Fix / 迷雾变化 / 切图时加一
        if (lastVer == rt.version() && now - lastFrameAt < 8000) draw = false;
        if (draw) {
            Fix f = rt.fix();
            double cx = 0, cy = 0;
            if (f != null && f.hasPosition()) { cx = f.worldX; cy = f.worldY; }
            double r = rt.cal().metersToUnits(100);
            double span = Math.max(1600, r * 2.2);
            double upp = span / (double) pw;
            try {
                int[] disp = rt.displayPixels();
                if (disp != null) {
                    MapDraw.renderColor(disp, rt.displayW(), rt.displayH(), cx, cy, upp, pw, ph,
                            rt.fogForDraw(), FogMap.Layer.SHOWN, 0x0A1325, 190, px);
                } else {
                    MapDraw.render(rt.plane(), rt.meta().unitsPerPx(), cx, cy, upp, pw, ph,
                            rt.fogForDraw(), FogMap.Layer.SHOWN, 0x0A1325, 190, px);
                }
                bmp.setPixels(px, 0, pw, 0, 0, pw, ph);
            } catch (Throwable ignored) { }
            lastVer = rt.version();
            lastFrameAt = now;
        }
        rect.set(0, 0, w, mapH);
        c.drawBitmap(bmp, null, rect, pImg);

        // 玩家位置：始终在视口中心
        pFill.setColor(0xCC0A1325);
        c.drawCircle(w / 2f, mapH / 2f, 6.5f, pFill);
        pFill.setColor(HudStyle.GOLD);
        c.drawCircle(w / 2f, mapH / 2f, 4.5f, pFill);
    }

    private void drawCta(Canvas c, float x0, float x1, long now) {
        boolean busy = now < ctaBusyUntil;
        rect.set(x0, CTA_Y, x1, CTA_Y + CTA_H);
        pFill.setColor(busy ? HudStyle.withAlpha(HudStyle.PRIMARY, 0.35f) : HudStyle.PRIMARY);
        c.drawRoundRect(rect, 10, 10, pFill);
        String t = busy ? "正在开启…" : "开启屏幕识别";
        pText.setTypeface(Typeface.DEFAULT_BOLD);
        pText.setTextSize(20);
        pText.setColor(busy ? HudStyle.INK : HudStyle.BG);
        float tw = pText.measureText(t);
        c.drawText(t, (x0 + x1 - tw) / 2f, CTA_Y + CTA_H / 2f + 7f, pText);
    }

    @Override public boolean tap(float x, float y) {
        if (rt.hasMap() && x >= HudGeometry.PANEL_W - 100 && x <= HudGeometry.PANEL_W - 2 && y >= 0 && y <= 34) {
            if (!rt.calibrating()) rt.calibrateBigMapAsync();     // 结果会弹提示；这里不弹，免得提示被截进要比对的画面
            return true;
        }
        float x0 = 10, x1 = HudGeometry.PANEL_W - 10;
        if (!FloatHud.monitorOn() && x >= x0 - 4 && x <= x1 + 4 && y >= CTA_Y - 4 && y <= CTA_Y + CTA_H + 4) {
            long now = System.currentTimeMillis();
            if (now < ctaBusyUntil) return true;
            ctaBusyUntil = now + CTA_BUSY_MS;
            HudControl.startMonitorFromOverlay(app);
            return true;
        }
        if (live() && x >= HudGeometry.PANEL_W - 36 && y >= lastMapH - 62 && y <= lastMapH) {
            host.link(this).zoomBy(y < lastMapH - 32 ? 1 : -1);
            return true;
        }
        if (rt.hasMap() && y >= 0 && y <= lastMapH) {
            FloatHud.openFullMap(app);     // 点地图：展开成全屏地图
            return true;
        }
        return false;
    }
}
