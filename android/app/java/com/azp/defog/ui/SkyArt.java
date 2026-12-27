package com.azp.defog.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.HashMap;
import java.util.Map;

/**
 * 程序化「星空 / 云海 / 星芒」美术：没有任何图片文件时的默认画面，零版权风险。
 * 与设计稿 shared.js 的 drawSky 逐行对应（同一个随机数序列，所以画面一致）。
 *
 * 每个图片槽位（slot）有一套配方 Recipe；没登记的槽位（比如你新增功能的 card_xxx）
 * 会按名字哈希自动挑一套配色，不需要改这个文件。
 */
public final class SkyArt {

    private SkyArt() { }

    public static final class Recipe {
        final int seed;
        final String[] light, dark;
        final float gx, gy, gold;
        final int clouds, sparkles;
        final boolean arcs, hills;

        Recipe(int seed, String[] light, String[] dark, float gx, float gy, int clouds, int sparkles,
               boolean arcs, boolean hills, float gold) {
            this.seed = seed; this.light = light; this.dark = dark; this.gx = gx; this.gy = gy;
            this.clouds = clouds; this.sparkles = sparkles; this.arcs = arcs; this.hills = hills; this.gold = gold;
        }
    }

    private static final Map<String, Recipe> R = new HashMap<>();

    private static String[] c(String a, String b, String c) { return new String[]{a, b, c}; }

    private static void r(String slot, int seed, String[] l, String[] d, float gx, float gy,
                          int clouds, int sparkles, boolean arcs, boolean hills, float gold) {
        R.put(slot, new Recipe(seed, l, d, gx, gy, clouds, sparkles, arcs, hills, gold));
    }

    static {
        r("hero", 7, c("#1C78E4", "#58B6F6", "#D4F0FF"), c("#071029", "#122B63", "#2D5BAE"), .78f, .30f, 6, 9, true, true, .25f);
        r("card_defog", 21, c("#2273E0", "#4FA9F2", "#C2E7FF"), c("#0A1A45", "#16408C", "#2F70C6"), .85f, .20f, 4, 5, true, false, .2f);
        r("card_perf", 34, c("#4B58E2", "#4C9AF0", "#A5DBFF"), c("#0E1245", "#233C94", "#3A7BD0"), .80f, .25f, 3, 8, true, false, .45f);
        r("card_map", 55, c("#12979A", "#37C0AE", "#BDF1D4"), c("#06292F", "#0F5C63", "#2A9C8F"), .82f, .22f, 3, 4, false, true, .2f);
        r("server_cn", 13, c("#2273E0", "#55B2F4", "#CBEBFF"), c("#0A1A45", "#16408C", "#2F70C6"), .8f, .25f, 2, 3, false, true, .2f);
        r("server_bili", 17, c("#E5527C", "#F28BA6", "#FFD7E1"), c("#3A0F26", "#7A2150", "#C04777"), .8f, .25f, 2, 3, false, true, .2f);
        r("server_tw", 19, c("#0F9B8C", "#45C5A7", "#C4F3DE"), c("#062B2B", "#0E5C57", "#2A9C84"), .8f, .25f, 2, 3, false, true, .2f);
        r("server_jp", 23, c("#DD4459", "#F27A7E", "#FFD3CE"), c("#3A0E18", "#7D2230", "#C24A55"), .8f, .25f, 2, 3, false, true, .2f);
        r("about", 144, c("#1C78E4", "#58B6F6", "#D4F0FF"), c("#071029", "#122B63", "#2D5BAE"), .2f, .3f, 4, 7, true, true, .3f);
    }

    /** 给没登记过的槽位（新功能）按名字挑一套 */
    private static final String[][][] SPARE = {
            {c("#2273E0", "#4FA9F2", "#C2E7FF"), c("#0A1A45", "#16408C", "#2F70C6")},
            {c("#4B58E2", "#4C9AF0", "#A5DBFF"), c("#0E1245", "#233C94", "#3A7BD0")},
            {c("#12979A", "#37C0AE", "#BDF1D4"), c("#06292F", "#0F5C63", "#2A9C8F")},
            {c("#8A55D8", "#8FA0F0", "#DCD7FF"), c("#1A0F45", "#35288F", "#6A58C8")},
            {c("#E5527C", "#F28BA6", "#FFD7E1"), c("#3A0F26", "#7A2150", "#C04777")},
    };

    public static Recipe recipe(String slot) {
        Recipe r = R.get(slot);
        if (r != null) return r;
        int h = Math.abs(slot.hashCode());
        String[][] p = SPARE[h % SPARE.length];
        r = new Recipe(h, p[0], p[1], .8f, .25f, 3, 5, h % 2 == 0, h % 3 == 0, .3f);
        R.put(slot, r);
        return r;
    }

    // ---------------- 随机数：mulberry32，与 JS 版逐位一致 ----------------
    private static final class Rng {
        int a;
        Rng(int seed) { a = seed; }
        double next() {
            a += 0x6D2B79F5;
            int t = (a ^ (a >>> 15)) * (1 | a);
            t = (t + (t ^ (t >>> 7)) * (61 | t)) ^ t;
            return (((long) (t ^ (t >>> 14))) & 0xFFFFFFFFL) / 4294967296.0;
        }
    }

    private static int argb(double a, int r, int g, int b) {
        return Color.argb((int) Math.round(Math.max(0, Math.min(1, a)) * 255), r, g, b);
    }

    /** 画一张 w×h（像素）的天空 */
    public static Bitmap render(String slot, int w, int h, boolean dark) {
        Bitmap bm = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
        draw(new Canvas(bm), w, h, recipe(slot), dark, Theme.density());
        return bm;
    }

    public static void draw(Canvas cv, int wi, int hi, Recipe rc, boolean dark, float u) {
        final float w = wi, h = hi;
        Rng R = new Rng(rc.seed);
        String[] col = dark ? rc.dark : rc.light;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1. 天空渐变
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{Color.parseColor(col[0]), Color.parseColor(col[1]), Color.parseColor(col[2])},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h, p);
        p.setShader(null);

        // 2. 日 / 月辉
        float gx = w * rc.gx, gy = h * rc.gy, gr = Math.max(w, h) * 0.62f;
        p.setShader(new RadialGradient(gx, gy, gr, argb(dark ? 0.20 : 0.60, 255, 255, 255),
                argb(0, 255, 255, 255), Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h, p);
        p.setShader(null);

        // 3. 星图弧线（虚线圆）
        if (rc.arcs) {
            Paint ap = new Paint(Paint.ANTI_ALIAS_FLAG);
            ap.setStyle(Paint.Style.STROKE);
            ap.setColor(argb(dark ? 0.14 : 0.20, 255, 255, 255));
            ap.setStrokeWidth(1 * u);
            ap.setPathEffect(new DashPathEffect(new float[]{2 * u, 7 * u}, 0));
            for (int i = 1; i <= 4; i++) cv.drawCircle(w * 0.88f, h * 1.05f, w * (0.14f + 0.15f * i), ap);
        }

        // 4. 夜空小星点
        if (dark) {
            int n = Math.round(w * h / (900 * u * u));
            for (int i = 0; i < n; i++) {
                double x = R.next() * w, y = R.next() * h * 0.8, r = (0.5 + R.next() * 0.9) * u, a = 0.25 + R.next() * 0.6;
                p.setColor(argb(a, 255, 255, 255));
                cv.drawCircle((float) x, (float) y, (float) r, p);
            }
        }

        // 5. 云：每朵一条 Path，半透明不会叠亮
        Path cloud = new Path();
        RectF rr = new RectF();
        for (int i = 0; i < rc.clouds; i++) {
            double x = R.next() * w * 1.1 - w * 0.05, y = h * (0.14 + R.next() * 0.58);
            double s = (0.7 + R.next() * 0.9) * u * Math.min(1.25, Math.max(0.55, w / (360 * u)));
            double a = dark ? 0.05 + R.next() * 0.07 : 0.16 + R.next() * 0.24;
            float W = (float) (120 * s);
            float fx = (float) x, fy = (float) y;
            cloud.reset();
            cloud.addCircle(fx + 0.27f * W, fy - 0.02f * W, 0.15f * W, Path.Direction.CW);
            cloud.addCircle(fx + 0.47f * W, fy - 0.11f * W, 0.22f * W, Path.Direction.CW);
            cloud.addCircle(fx + 0.71f * W, fy - 0.03f * W, 0.16f * W, Path.Direction.CW);
            rr.set(fx + 0.10f * W, fy - 0.04f * W, fx + 0.10f * W + 0.78f * W, fy - 0.04f * W + 0.17f * W);
            cloud.addRoundRect(rr, 0.085f * W, 0.085f * W, Path.Direction.CW);
            p.setColor(argb(a, 255, 255, 255));
            cv.drawPath(cloud, p);
        }

        // 6. 远山 / 星原
        if (rc.hills) {
            int[] hc = dark ? new int[]{argb(0.55, 30, 70, 140), argb(0.92, 12, 32, 78)}
                    : new int[]{argb(0.55, 150, 225, 210), argb(0.78, 60, 185, 165)};
            Path hp = new Path();
            for (int k = 0; k < 2; k++) {
                double base = h * (k == 0 ? 0.80 : 0.90), amp = h * (k == 0 ? 0.05 : 0.04);
                double ph = R.next() * 6.28, fr = 1.2 + R.next() * 1.2;
                hp.reset();
                hp.moveTo(0, h);
                float step = 6 * u;
                for (float x = 0; x <= w + step; x += step) {
                    double t = x / w;
                    hp.lineTo(x, (float) (base + amp * Math.sin(t * fr * 6.283 + ph)
                            + amp * 0.5 * Math.sin(t * fr * 13.1 + ph * 2)));
                }
                hp.lineTo(w, h);
                hp.close();
                p.setColor(hc[k]);
                cv.drawPath(hp, p);
            }
        }

        // 7. 星芒
        Path sp = new Path();
        for (int i = 0; i < rc.sparkles; i++) {
            double x = (0.06 + R.next() * 0.88) * w, y = (0.08 + R.next() * 0.62) * h;
            double r = (3 + R.next() * 6.5) * u;
            boolean gold = R.next() < rc.gold;
            double a = 0.55 + R.next() * 0.45;
            int cr = 255, cg = gold ? 214 : 255, cb = gold ? 102 : 255;
            float fx = (float) x, fy = (float) y, fr = (float) r;
            if (r > 6 * u) {
                p.setShader(new RadialGradient(fx, fy, fr * 2.6f, argb(0.35 * a, cr, cg, cb),
                        argb(0, cr, cg, cb), Shader.TileMode.CLAMP));
                cv.drawCircle(fx, fy, fr * 2.6f, p);
                p.setShader(null);
            }
            float k = fr * 0.16f;
            sp.reset();
            sp.moveTo(fx, fy - fr);
            sp.quadTo(fx + k, fy - k, fx + fr, fy);
            sp.quadTo(fx + k, fy + k, fx, fy + fr);
            sp.quadTo(fx - k, fy + k, fx - fr, fy);
            sp.quadTo(fx - k, fy - k, fx, fy - fr);
            p.setColor(argb(a, cr, cg, cb));
            cv.drawPath(sp, p);
        }
    }
}
