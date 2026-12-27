package com.azp.defog.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** 显示 {@link Icons} 里的一个图标。尺寸与颜色在构造时给定（dp / ARGB）。 */
public class IconView extends View {

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Icons.Glyph glyph;
    private final int px;
    private final float stroke;

    public IconView(Context c, String name, float sizeDp, int color) {
        this(c, name, sizeDp, color, 1.8f);
    }

    public IconView(Context c, String name, float sizeDp, int color, float stroke) {
        super(c);
        this.px = Theme.dp(sizeDp);
        this.stroke = stroke;
        this.glyph = Icons.glyph(name);
        p.setColor(color);
    }

    public void setIcon(String name) {
        glyph = Icons.glyph(name);
        invalidate();
    }

    public void setColor(int color) {
        p.setColor(color);
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(px, px);
    }

    @Override
    protected void onDraw(Canvas c) {
        Icons.draw(c, glyph, 0, 0, Math.min(getWidth(), getHeight()), p, stroke);
    }
}
