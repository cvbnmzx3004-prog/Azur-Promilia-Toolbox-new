package com.azp.defog.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;

/**
 * 槽位美术：有真实图片就居中（按焦点）裁切铺满，没有就画程序化星空。
 * 可叠一层遮罩，保证白色文字在任何图片上都看得清。
 */
public class ArtView extends View {

    public enum Scrim { NONE, LEFT, BOTTOM, SOFT_LEFT }

    private final String slot;
    private Scrim scrim = Scrim.NONE;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint scrimPaint = new Paint();
    private final Matrix m = new Matrix();
    private Bitmap bmp;
    private boolean real;

    public ArtView(Context c, String slot) {
        super(c);
        this.slot = slot;
    }

    public ArtView scrim(Scrim s) {
        this.scrim = s;
        return this;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w <= 0 || h <= 0) return;
        Bitmap b = Art.load(getContext(), slot, w);
        real = b != null;
        bmp = real ? b : Art.sky(slot, w, h, Theme.dark);

        if (real) {
            float[] f = Art.focus(getContext(), slot);
            float s = Math.max(w / (float) b.getWidth(), h / (float) b.getHeight());
            float dx = (w - b.getWidth() * s) * f[0];
            float dy = (h - b.getHeight() * s) * f[1];
            m.reset();
            m.postScale(s, s);
            m.postTranslate(dx, dy);
        }

        int navy = Color.rgb(7, 26, 60);
        switch (scrim) {
            case LEFT:
                scrimPaint.setShader(new LinearGradient(0, 0, w, 0,
                        new int[]{Theme.alpha(navy, .70f), Theme.alpha(navy, .38f), Theme.alpha(navy, .04f)},
                        new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
                break;
            case SOFT_LEFT:
                scrimPaint.setShader(new LinearGradient(0, 0, w, 0,
                        new int[]{Theme.alpha(navy, .62f), Theme.alpha(navy, .25f), Theme.alpha(navy, .02f)},
                        new float[]{0f, 0.7f, 1f}, Shader.TileMode.CLAMP));
                break;
            case BOTTOM:
                scrimPaint.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{Theme.alpha(navy, 0f), Theme.alpha(navy, .45f)},
                        null, Shader.TileMode.CLAMP));
                break;
            default:
                scrimPaint.setShader(null);
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        if (bmp == null) return;
        if (real) c.drawBitmap(bmp, m, paint);
        else c.drawBitmap(bmp, 0, 0, paint);
        if (real && Theme.dark) c.drawColor(0x40000000);   // 深色模式把真实图片压暗一点
        if (scrim != Scrim.NONE) c.drawRect(0, 0, getWidth(), getHeight(), scrimPaint);
    }
}
