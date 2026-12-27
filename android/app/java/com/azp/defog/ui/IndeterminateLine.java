package com.azp.defog.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** 顶栏下方的细进度线：忙的时候来回流动，闲时隐藏（占位不抖动）。 */
public class IndeterminateLine extends View {

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private ValueAnimator anim;
    private float t;
    private boolean running;

    public IndeterminateLine(Context c) {
        super(c);
        track.setColor(Theme.PRIMARY_S);
        setVisibility(INVISIBLE);
    }

    public void setRunning(boolean on) {
        if (on == running) return;
        running = on;
        if (on) {
            setVisibility(VISIBLE);
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(1100);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.setInterpolator(new LinearInterpolator());
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    t = (Float) a.getAnimatedValue();
                    invalidate();
                }
            });
            anim.start();
        } else {
            if (anim != null) anim.cancel();
            setVisibility(INVISIBLE);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (anim != null) anim.cancel();
        running = false;
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        r.set(0, 0, w, h);
        c.drawRoundRect(r, h / 2, h / 2, track);
        float len = w * 0.38f;
        float x = -len + (w + len) * t;
        bar.setShader(new LinearGradient(x, 0, x + len, 0, Theme.PRIMARY, Theme.GOLD, Shader.TileMode.CLAMP));
        c.save();
        c.clipRect(0, 0, w, h);
        r.set(x, 0, x + len, h);
        c.drawRoundRect(r, h / 2, h / 2, bar);
        c.restore();
    }
}
