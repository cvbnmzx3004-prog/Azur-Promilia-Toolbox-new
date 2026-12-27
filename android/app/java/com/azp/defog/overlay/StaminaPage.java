package com.azp.defog.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import com.azp.defog.stamina.StaminaStore;
import com.azp.defog.stamina.StaminaTracker;

/**
 * 原初之流页：原初之流（大数字 + 进度条 + 下一点 + 回满）、晶钥石、异辉晶钥石。
 * 数据来自 StaminaTracker（和工具里的体力助手页同一份），字由 HudData 算好，这里只管画。
 * 版面按设计书（176×184u，内边距 10u / 8u，字号不小于 20u）。
 *
 * 屏幕识别监视没开时，读数只是按恢复速度推算的：最下面一行（晶钥 / 异辉）换成一个「开启屏幕识别」按钮，
 * 点一下就开启监视（见 HudControl.startMonitorFromOverlay）；监视开着时这一行还是晶钥 / 异辉。
 */
public final class StaminaPage extends HudPage {

    private static final float CTA_Y = 110, CTA_H = 36;      // 按钮：y 110～146，内容区高 150
    private static final long CTA_BUSY_MS = 6000;             // 点了之后「正在开启…」显示多久，期间不重复触发

    private final Context app;
    private final StaminaTracker tracker;
    private volatile long ctaBusyUntil;
    private volatile HudData data = HudData.of(null, 0);

    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    public StaminaPage(Context c) {
        app = c.getApplicationContext();
        tracker = StaminaStore.tracker(c);
        pText.setTypeface(Typeface.DEFAULT);
        refresh(System.currentTimeMillis());
    }

    @Override public String title() { return "原初之流"; }

    @Override public int dot() { return data.dot; }

    @Override public void tick(long now) { refresh(now); }

    /** 刷新数据；返回显示出来的内容有没有变（没变就不用重画） */
    public boolean refresh(long now) {
        HudData d = HudData.of(tracker.snapshot(), now);
        boolean changed = !d.sameAs(data);
        data = d;
        return changed;
    }

    public HudData data() { return data; }

    @Override public void draw(Canvas c, float w, float h, long now) {
        HudData d = data;
        float x0 = 10, x1 = w - 10;

        // 大数字 + 「/300」
        float base = 40;
        pText.setTypeface(Typeface.DEFAULT_BOLD);
        pText.setTextSize(42);
        pText.setColor(HudStyle.GOLD);
        c.drawText(d.big, x0, base, pText);
        float bw = pText.measureText(d.big);
        pText.setTypeface(Typeface.DEFAULT);
        pText.setTextSize(20);
        pText.setColor(HudStyle.INK2);
        c.drawText(d.capText, x0 + bw + 6, base, pText);

        // 进度条
        float by = 51, bh = 6;
        pFill.setColor(HudStyle.TRACK);
        rect.set(x0, by, x1, by + bh);
        c.drawRoundRect(rect, bh / 2, bh / 2, pFill);
        if (d.frac > 0) {
            pFill.setColor(HudStyle.PRIMARY);
            rect.set(x0, by, x0 + (x1 - x0) * d.frac, by + bh);
            c.drawRoundRect(rect, bh / 2, bh / 2, pFill);
        }

        // 下一点 / 回满
        row(c, "下一点", d.nextText, x0, x1, 62);
        row(c, "回满", d.fullText, x0, x1, 86);

        if (FloatHud.monitorOn()) {
            // 分隔线
            pFill.setColor(HudStyle.SEP);
            c.drawRect(x0, 113, x1, 114, pFill);

            // 周常：晶钥 / 异辉
            pair(c, "晶钥", d.keyText, "异辉", d.hexText, x0, x1, 117);
        } else {
            drawCta(c, x0, x1, now);
        }
    }

    /** 监视没开：一个整行宽的按钮。点过之后变灰并写「正在开启…」 */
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
        if (FloatHud.monitorOn()) return false;
        float x0 = 10, x1 = HudGeometry.PANEL_W - 10;
        if (x < x0 - 4 || x > x1 + 4 || y < CTA_Y - 4 || y > CTA_Y + CTA_H + 4) return false;
        long now = System.currentTimeMillis();
        if (now < ctaBusyUntil) return true;
        ctaBusyUntil = now + CTA_BUSY_MS;
        HudControl.startMonitorFromOverlay(app);
        return true;
    }

    /** 一行：左边标签（次要色），右边数值（主色粗体，右对齐） */
    private void row(Canvas c, String label, String value, float x0, float x1, float top) {
        float base = top + 18;
        pText.setTypeface(Typeface.DEFAULT);
        pText.setTextSize(20);
        pText.setColor(HudStyle.INK2);
        c.drawText(label, x0, base, pText);
        pText.setTypeface(Typeface.DEFAULT_BOLD);
        pText.setColor(HudStyle.INK);
        float vw = pText.measureText(value);
        c.drawText(value, x1 - vw, base, pText);
    }

    /** 一行里放两组「标签 数值」：左组靠左，右组靠右 */
    private void pair(Canvas c, String l1, String v1, String l2, String v2, float x0, float x1, float top) {
        float base = top + 18;
        pText.setTextSize(20);
        pText.setTypeface(Typeface.DEFAULT);
        pText.setColor(HudStyle.INK2);
        c.drawText(l1, x0, base, pText);
        float lw = pText.measureText(l1);
        pText.setTypeface(Typeface.DEFAULT_BOLD);
        pText.setColor(HudStyle.INK);
        c.drawText(" " + v1, x0 + lw, base, pText);

        pText.setTypeface(Typeface.DEFAULT_BOLD);
        float vw = pText.measureText(" " + v2);
        pText.setTypeface(Typeface.DEFAULT);
        float lw2 = pText.measureText(l2);
        float startX = x1 - vw - lw2;
        pText.setColor(HudStyle.INK2);
        c.drawText(l2, startX, base, pText);
        pText.setTypeface(Typeface.DEFAULT_BOLD);
        pText.setColor(HudStyle.INK);
        c.drawText(" " + v2, startX + lw2, base, pText);
    }
}
