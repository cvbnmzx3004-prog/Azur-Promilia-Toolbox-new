package com.azp.defog.maplive;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

import com.azp.defog.mapnav.Fix;
import com.azp.defog.mapnav.FogMap;
import com.azp.defog.mapnav.MapDraw;

/**
 * 全屏「互动地图同步」视图：本机地图包（彩色底图）+ 迷雾 + 玩家位置（默认跟随），
 * 单指拖动、双指缩放看全图，右下角「回到我的位置」回到跟随。
 * 迷雾由用户开关（rt.fogOn）。点位在联网星图里看，这里只看迷雾擦除进度。
 * 放在 MapActivity 里盖在 promilia.wiki 网页上，由页面右上角的「同步」开关控制；
 * 不依赖第三方网页脚本，和浮窗地图页共用 MapRuntime / MapDraw。
 */
public final class MapScreenView extends View {

    private final MapRuntime rt;
    private final Paint pImg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF btnReset = new RectF();
    private Bitmap bmp;
    private int[] px;
    private int pw, ph;
    private int lastVer = -1;
    private double lastCx = Double.NaN, lastCy = Double.NaN, lastUpp = Double.NaN;

    private double offX, offY;          // 相对玩家的偏移（世界单位）
    private double zoom = 1;            // >1 放大
    private float downX, downY, lastX, lastY;
    private boolean moved;
    private float prevPinch;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (getVisibility() != VISIBLE) return;
            long now = System.currentTimeMillis();
            rt.tick(now);
            invalidate();
            ui.postDelayed(this, 500);
        }
    };

    public MapScreenView(Context c) {
        super(c);
        rt = MapRuntime.get(c);
        setBackgroundColor(0xFF0A1325);
        pImg.setFilterBitmap(true);
        pText.setTypeface(Typeface.DEFAULT);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 500);
    }

    @Override protected void onDetachedFromWindow() {
        ui.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    private double baseUpp(int w, int h) {
        double r = rt.cal() == null ? 800 : rt.cal().metersToUnits(100);
        double span = Math.max(2400, r * 2.4);
        return span / Math.min(w, h);
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        c.drawColor(0xFF0A1325);
        if (!rt.hasMap()) {
            pText.setTextSize(28);
            pText.setColor(0xFFA9B9D6);
            c.drawText("还没有导入地图包", 40, h / 2f - 10, pText);
            pText.setTextSize(22);
            pText.setColor(0xFF6E83A7);
            c.drawText("设置 → 游戏内浮窗 → 地图包：扫描并导入（1.3.0020 起用 4096² 底图）", 40, h / 2f + 30, pText);
            return;
        }
        if (px == null || pw != w || ph != h) {
            pw = w; ph = h;
            px = new int[w * h];
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            lastCx = lastCy = Double.NaN;
        }
        Fix fx = rt.fix();
        boolean hasPos = fx != null && fx.hasPosition();
        double px0 = hasPos ? fx.worldX : 0, py0 = hasPos ? fx.worldY : 0;
        double upp = baseUpp(w, h) / zoom;
        double cx = px0 + offX, cy = py0 + offY;
        if (lastVer != rt.version() || cx != lastCx || cy != lastCy || upp != lastUpp) {
            try {
                int[] disp = rt.displayPixels();
                if (disp != null) {
                    MapDraw.renderColor(disp, rt.displayW(), rt.displayH(), cx, cy, upp, w, h,
                            rt.fogForDraw(), FogMap.Layer.SHOWN, 0x0A1325, 190, px);
                } else {
                    MapDraw.render(rt.plane(), rt.meta().unitsPerPx(), cx, cy, upp, w, h,
                            rt.fogForDraw(), FogMap.Layer.SHOWN, 0x0A1325, 190, px);
                }
                bmp.setPixels(px, 0, w, 0, 0, w, h);
            } catch (Throwable ignored) { }
            lastVer = rt.version();
            lastCx = cx; lastCy = cy; lastUpp = upp;
        }
        rect.set(0, 0, w, h);
        c.drawBitmap(bmp, null, rect, pImg);

        // 玩家位置（拖动后可能不在中心）
        if (hasPos) {
            float mx = (float) (w / 2.0 + (px0 - cx) / upp);
            float my = (float) (h / 2.0 + (py0 - cy) / upp);
            if (mx >= 0 && mx <= w && my >= 0 && my <= h) {
                pFill.setColor(0xCC0A1325);
                c.drawCircle(mx, my, 26, pFill);
                pFill.setColor(0xFFFFC95E);
                c.drawCircle(mx, my, 18, pFill);
            }
        }

        // 顶部状态条
        pFill.setColor(0xCC0A1325);
        rect.set(24, 24, w - 24, 104);
        c.drawRoundRect(rect, 18, 18, pFill);
        pText.setTypeface(Typeface.DEFAULT_BOLD);
        pText.setTextSize(30);
        pText.setColor(0xFFEAF1FF);
        c.drawText(rt.mapTitle() + " · " + rt.statusText(), 44, 70, pText);
        pText.setTypeface(Typeface.DEFAULT);
        pText.setTextSize(19);
        pText.setColor(0xFF6E83A7);
        c.drawText(rt.fogOn() ? "单指拖动 · 双指缩放 · 右下角回到我的位置（不联网）"
                : "迷雾已关闭（设置里可开启）· 单指拖动 · 双指缩放（不联网）", 44, 96, pText);

        // 右下角「回到我的位置」
        btnReset.set(w - 300, h - 96, w - 24, h - 44);
        pFill.setColor(0xDD1B2B48);
        c.drawRoundRect(btnReset, 16, 16, pFill);
        pText.setTypeface(Typeface.DEFAULT_BOLD);
        pText.setTextSize(21);
        pText.setColor(0xFFFFC95E);
        String bt = "回到我的位置";
        c.drawText(bt, btnReset.left + (btnReset.width() - pText.measureText(bt)) / 2f, btnReset.bottom - 15, pText);

        // 底部署名
        pText.setTypeface(Typeface.DEFAULT);
        pText.setTextSize(18);
        pText.setColor(0xFF6E83A7);
        c.drawText("底图：本机导入（仅供个人使用）· 迷雾只存在本机", 36, h - 14, pText);
    }

    private float pinchDist(MotionEvent e) {
        if (e.getPointerCount() < 2) return 0;
        float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                moved = false;
                prevPinch = 0;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                prevPinch = pinchDist(e);
                moved = true;
                return true;
            case MotionEvent.ACTION_MOVE: {
                int n = e.getPointerCount();
                if (n >= 2) {
                    float d = pinchDist(e);
                    if (prevPinch > 0 && d > 0) {
                        zoom = Math.max(0.15, Math.min(12, zoom * (d / prevPinch)));
                        prevPinch = d;
                        invalidate();
                    }
                    return true;
                }
                float x = e.getX(), y = e.getY();
                if (Math.abs(x - downX) > 10 || Math.abs(y - downY) > 10) moved = true;
                if (moved && rt.hasMap()) {
                    double upp = baseUpp(getWidth(), getHeight()) / zoom;
                    offX -= (x - lastX) * upp;
                    offY -= (y - lastY) * upp;
                    invalidate();
                }
                lastX = x; lastY = y;
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP:
                prevPinch = 0;
                return true;
            case MotionEvent.ACTION_UP:
                if (!moved && btnReset.contains(e.getX(), e.getY())) {
                    offX = 0; offY = 0; zoom = 1;
                    invalidate();
                }
                return true;
        }
        return true;
    }
}
