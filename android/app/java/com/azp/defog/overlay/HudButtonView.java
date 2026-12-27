package com.azp.defog.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

/**
 * 收起时的圆按钮：中间是原初之流当前值，展开时整颗变金色，钉住时右上角多一个小点，战斗中变淡。
 * 窗口（触摸区）比可见的圆大一圈，好点中；绘制全部在这里，不用布局。
 */
final class HudButtonView extends View {

    private final float u;          // 1u 的像素数（已含尺寸档倍率）
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String label = "?";
    private int dot = HudData.DOT_NONE;
    private boolean on, pinned;

    HudButtonView(Context c, float uScaled) {
        super(c);
        this.u = uScaled;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2 * u);
        ring.setColor(HudStyle.GOLD);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setTextAlign(Paint.Align.CENTER);
    }

    void set(String label, int dot) {
        if (label == null) label = "?";
        if (label.equals(this.label) && dot == this.dot) return;
        this.label = label;
        this.dot = dot;
        invalidate();
    }

    void setOn(boolean v) { if (on != v) { on = v; invalidate(); } }

    void setPinned(boolean v) { if (pinned != v) { pinned = v; invalidate(); } }

    void setDim(boolean dim) { setAlpha(dim ? 0.35f : 1f); }

    @Override protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = 26 * u;                                   // 可见直径 52u
        fill.setColor(on ? HudStyle.BTN_ON : HudStyle.BTN_BG);
        c.drawCircle(cx, cy, r, fill);
        c.drawCircle(cx, cy, r - u, ring);

        // 数字：不超过圆的 70% 宽
        text.setColor(on ? HudStyle.BG : HudStyle.GOLD);
        float size = 18 * u;
        text.setTextSize(size);
        float max = r * 1.4f;
        float w = text.measureText(label);
        if (w > max) text.setTextSize(size * max / w);
        Paint.FontMetrics fm = text.getFontMetrics();
        c.drawText(label, cx, cy - (fm.ascent + fm.descent) / 2f, text);

        // 状态点（左下，避开数字）
        fill.setColor(HudStyle.dotColor(dot));
        c.drawCircle(cx + r * 0.62f, cy + r * 0.62f, 4.5f * u, fill);

        if (pinned) {                                       // 钉住：右上角一个小点
            fill.setColor(HudStyle.INK);
            c.drawCircle(cx + r * 0.62f, cy - r * 0.62f, 4.5f * u, fill);
        }
    }
}
