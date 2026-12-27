package com.azp.defog.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.List;

/**
 * 展开后的面板：圆角底、页签行（只有一页时只写标题）、当前页的内容。全部画在「u 单位」的画布上
 * （176×184，标准档），按屏幕高度和尺寸档整体缩放，所以字号、间距和游戏 HUD 同比例。
 */
final class HudPanelView extends View {

    static final float W = HudGeometry.PANEL_W, H = HudGeometry.PANEL_H;
    static final float HEADER = 34f;            // 页签行高度（含上内边距）

    private final float scale;                  // 1u 的像素数（已含尺寸档倍率）
    private final List<HudPage> pages;
    private int sel = 0;
    private final Runnable onInteract;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float[] tabL = new float[8], tabR = new float[8];

    HudPanelView(Context c, float uScaled, List<HudPage> pages, Runnable onInteract) {
        super(c);
        this.scale = uScaled;
        this.pages = pages;
        this.onInteract = onInteract;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1f);
        stroke.setColor(HudStyle.STROKE);
    }

    HudPage page() { return pages.get(Math.min(sel, pages.size() - 1)); }

    @Override protected void onDraw(Canvas c) {
        c.scale(scale, scale);
        long now = System.currentTimeMillis();
        float[] hole = page().hole();
        c.save();
        if (hole != null) c.clipOutRect(hole[0], HEADER + hole[1], hole[2], HEADER + hole[3]);   // 露出下面的联网星图
        rect.set(0.5f, 0.5f, W - 0.5f, H - 0.5f);
        fill.setColor(HudStyle.PANEL_BG);
        c.drawRoundRect(rect, 14, 14, fill);
        c.drawRoundRect(rect, 14, 14, stroke);
        c.restore();

        // 页签行
        float x = 10;
        text.setTextSize(20);
        for (int i = 0; i < pages.size() && i < tabL.length; i++) {
            boolean a = i == sel;
            text.setTypeface(a ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            text.setColor(a ? HudStyle.INK : HudStyle.INK3);
            String t = pages.get(i).title();
            float w = text.measureText(t);
            c.drawText(t, x, 27, text);
            tabL[i] = x - 6;
            tabR[i] = x + w + 6;
            if (a && pages.size() > 1) {
                fill.setColor(HudStyle.GOLD);
                c.drawRect(x, 31, x + w, 34, fill);
            }
            x += w + 14;
        }
        // 状态点
        fill.setColor(HudStyle.dotColor(page().dot()));
        c.drawCircle(W - 16, 21, 5.5f, fill);

        // 内容
        c.save();
        c.translate(0, HEADER);
        c.clipRect(0, 0, W, H - HEADER);
        page().draw(c, W, H - HEADER, now);
        c.restore();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (onInteract != null) onInteract.run();
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            float x = e.getX() / scale, y = e.getY() / scale;
            if (y < HEADER) {
                if (pages.size() > 1) {
                    for (int i = 0; i < pages.size() && i < tabL.length; i++) {
                        if (x >= tabL[i] && x <= tabR[i] && i != sel) {
                            pages.get(sel).onHide();
                            sel = i;
                            pages.get(sel).onShow();
                            invalidate();
                            break;
                        }
                    }
                }
            } else if (page().tap(x, y - HEADER)) {
                invalidate();          // 点中了页面里的按钮：立刻重画一次，让按钮的「正在开启…」马上出现
            }
        }
        return true;
    }
}
