package com.azp.defog.ui;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 代码内置的线性图标（24×24 网格），不依赖任何图片资源。
 *
 * 图标用一行文本描述（与设计稿 shared.js 里的 ICONS 完全相同）：
 *   M x y | L x y | H x | V y | C x1 y1 x2 y2 x y | Q x1 y1 x y | Z   全部绝对坐标
 *   O cx cy r  描边圆    F cx cy r  实心圆    R x y w h r  描边圆角矩形
 *   行首 # 表示整体填充（实心图标）
 * 新增图标：往 DSL 里加一行即可，名字随便取。
 */
public final class Icons {

    private Icons() { }

    private static final Map<String, String> DSL = new HashMap<>();
    private static final Map<String, Glyph> CACHE = new HashMap<>();

    static {
        d("back", "M15 5 L8 12 L15 19");
        d("chevron", "M9 5 L16 12 L9 19");
        d("close", "M6 6 L18 18 M18 6 L6 18");
        d("check", "M5 12.5 L10 17.5 L19 7");
        d("plus", "M12 5 V19 M5 12 H19");
        d("refresh", "M19 12 C19 15.9 15.9 19 12 19 C8.1 19 5 15.9 5 12 C5 8.1 8.1 5 12 5 C14.2 5 16.1 6 17.4 7.6 M17.6 3.6 V7.9 H13.3");
        d("copy", "R9 8 11 12.5 2.2 M6.5 16 H6 Q4 16 4 14 V6 Q4 4 6 4 H13 Q15 4 15 6 V6.5");
        d("eye", "M2.5 12 C5 7.6 8.3 5.5 12 5.5 C15.7 5.5 19 7.6 21.5 12 C19 16.4 15.7 18.5 12 18.5 C8.3 18.5 5 16.4 2.5 12 Z O12 12 3.1");
        d("bolt", "M13.2 3 L5.2 13.6 H11 L10.2 21 L18.8 10.2 H13 Z");
        d("map", "M12 21 C8 16.6 6 13.6 6 10.6 C6 7.3 8.7 4.6 12 4.6 C15.3 4.6 18 7.3 18 10.6 C18 13.6 16 16.6 12 21 Z O12 10.6 2.4");
        d("info", "O12 12 9 M12 11 V16.5 F12 7.9 1.15");
        d("log", "M7 3.5 H14 L19 8.5 V19.5 Q19 20.5 18 20.5 H7 Q6 20.5 6 19.5 V4.5 Q6 3.5 7 3.5 Z M14 3.5 V8.5 H19 M9 13 H16 M9 16.5 H14");
        d("update", "M12 4 V15 M7.5 11 L12 15.5 L16.5 11 M5 19.5 H19");
        d("chat", "M5.5 5 H18.5 Q20.5 5 20.5 7 V14 Q20.5 16 18.5 16 H11 L7 19.5 V16 H5.5 Q3.5 16 3.5 14 V7 Q3.5 5 5.5 5 Z");
        d("tv", "R3.5 7 17 12.5 3 M8 3.5 L10.3 7 M16 3.5 L13.7 7 F9.2 13 1 F14.8 13 1");
        d("warn", "M12 3.8 L21 19.5 H3 Z M12 10 V14.3 F12 16.9 1.05");
        d("sparkle", "#M12 2.5 Q12.9 11.1 21.5 12 Q12.9 12.9 12 21.5 Q11.1 12.9 2.5 12 Q11.1 11.1 12 2.5 Z");
        d("scan", "O10.5 10.5 6 M15 15 L20 20");
        d("wand", "M4.5 19.5 L13.5 10.5 M17 3.5 Q17.3 6.7 20.5 7 Q17.3 7.3 17 10.5 Q16.7 7.3 13.5 7 Q16.7 6.7 17 3.5 Z");
        d("undo", "M9 7 L4.5 11.5 L9 16 M5 11.5 H14.5 C17.5 11.5 19.5 13.7 19.5 16.5");
        d("trash", "M5 7 H19 M9.5 7 V4.5 H14.5 V7 M7 7 L8 19.5 Q8.1 20.5 9 20.5 H15 Q15.9 20.5 16 19.5 L17 7 M10.5 11 V16.5 M13.5 11 V16.5");
        d("radar", "O12 12 8.5 O12 12 4.2 M12 12 L18 6");
        d("gauge", "M4 16 C4 10.6 7.6 6.5 12 6.5 C16.4 6.5 20 10.6 20 16 M12 16 L16 10.8 F12 16 1.5 M3.8 16 H5.6 M18.4 16 H20.2");
        d("lock", "R6 10.5 12 9.5 2.4 M8.5 10.5 V8 C8.5 5.8 10 4.5 12 4.5 C14 4.5 15.5 5.8 15.5 8 V10.5 F12 15.2 1.25");
        d("phone", "R7 3 10 18 2.6 M10.5 18 H13.5");
        d("net", "F12 18.4 1.2 M8.3 15 C10.4 13.1 13.6 13.1 15.7 15 M5.2 11.8 C8.9 8.4 15.1 8.4 18.8 11.8 M2.6 8.6 C7.6 4 16.4 4 21.4 8.6");
        d("folder", "M3.5 7 Q3.5 5.5 5 5.5 H9.5 L11.5 7.5 H19 Q20.5 7.5 20.5 9 V17.5 Q20.5 19 19 19 H5 Q3.5 19 3.5 17.5 Z");
        d("link", "M14 4 H20 V10 M20 4 L11 13 M18 14 V18.5 Q18 20 16.5 20 H5.5 Q4 20 4 18.5 V7.5 Q4 6 5.5 6 H10");
        d("toolbox", "R3.5 8 17 11.5 3 M9 8 V6.2 Q9 4.6 10.6 4.6 H13.4 Q15 4.6 15 6.2 V8 M3.5 13 H20.5 F12 13 1.3");
        d("shield", "M12 3 L19 6 V11.5 C19 16 16 19.5 12 21 C8 19.5 5 16 5 11.5 V6 Z M9 12 L11.2 14.2 L15.2 10");
        d("star", "#M12 3 L14.6 9 L21 9.6 L16.2 13.9 L17.6 20.3 L12 17 L6.4 20.3 L7.8 13.9 L3 9.6 L9.4 9 Z");
        d("heart", "M12 20 C5 14.8 3 11.5 3 8.6 C3 6 5 4.3 7.2 4.3 C9.2 4.3 11 5.5 12 7.3 C13 5.5 14.8 4.3 16.8 4.3 C19 4.3 21 6 21 8.6 C21 11.5 19 14.8 12 20 Z");
        d("palette", "O12 12 8.5 F8 10.5 1.2 F12 7.6 1.2 F16 10.5 1.2 F9 15.2 1.2");
        d("edit", "M4 20 L4.8 15.8 L16 4.6 Q17 3.6 18.2 4.6 L19.4 5.8 Q20.4 7 19.4 8 L8.2 19.2 Z M14 6.8 L17.2 10");
    }

    private static void d(String name, String dsl) { DSL.put(name, dsl); }

    /** 解析后的图标 */
    public static final class Glyph {
        final Path path = new Path();
        boolean fill;
        final List<float[]> circles = new ArrayList<>();   // cx, cy, r, filled(0/1)
        final List<float[]> rects = new ArrayList<>();     // x, y, w, h, r
    }

    public static boolean has(String name) { return DSL.containsKey(name); }

    public static Glyph glyph(String name) {
        Glyph g = CACHE.get(name);
        if (g == null) {
            String dsl = DSL.get(name);
            g = parse(dsl == null ? DSL.get("sparkle") : dsl);
            CACHE.put(name, g);
        }
        return g;
    }

    private static Glyph parse(String dsl) {
        Glyph g = new Glyph();
        String s = dsl;
        if (s.startsWith("#")) { g.fill = true; s = s.substring(1); }

        // 字母和数字之间没有空格，先切成 token
        List<String> t = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isLetter(ch)) {
                if (b.length() > 0) { t.add(b.toString()); b.setLength(0); }
                t.add(String.valueOf(ch));
            } else if (ch == ' ') {
                if (b.length() > 0) { t.add(b.toString()); b.setLength(0); }
            } else {
                b.append(ch);
            }
        }
        if (b.length() > 0) t.add(b.toString());

        int i = 0;
        float cx = 0, cy = 0;
        while (i < t.size()) {
            char c = t.get(i++).charAt(0);
            switch (c) {
                case 'M': cx = f(t, i); cy = f(t, i + 1); g.path.moveTo(cx, cy); i += 2; break;
                case 'L': cx = f(t, i); cy = f(t, i + 1); g.path.lineTo(cx, cy); i += 2; break;
                case 'H': cx = f(t, i); g.path.lineTo(cx, cy); i += 1; break;
                case 'V': cy = f(t, i); g.path.lineTo(cx, cy); i += 1; break;
                case 'C':
                    g.path.cubicTo(f(t, i), f(t, i + 1), f(t, i + 2), f(t, i + 3), f(t, i + 4), f(t, i + 5));
                    cx = f(t, i + 4); cy = f(t, i + 5); i += 6; break;
                case 'Q':
                    g.path.quadTo(f(t, i), f(t, i + 1), f(t, i + 2), f(t, i + 3));
                    cx = f(t, i + 2); cy = f(t, i + 3); i += 4; break;
                case 'Z': g.path.close(); break;
                case 'O': g.circles.add(new float[]{f(t, i), f(t, i + 1), f(t, i + 2), 0}); i += 3; break;
                case 'F': g.circles.add(new float[]{f(t, i), f(t, i + 1), f(t, i + 2), 1}); i += 3; break;
                case 'R': g.rects.add(new float[]{f(t, i), f(t, i + 1), f(t, i + 2), f(t, i + 3), f(t, i + 4)}); i += 5; break;
                default: break;
            }
        }
        return g;
    }

    private static float f(List<String> t, int i) {
        return Float.parseFloat(t.get(i));
    }

    private static final RectF TMP = new RectF();

    /**
     * 在 (left, top) 处画 size×size 的图标。paint 的颜色由调用方设置；
     * stroke 是 24 网格里的线宽（默认 1.8）。
     */
    public static void draw(Canvas c, Glyph g, float left, float top, float size, Paint p, float stroke) {
        c.save();
        c.translate(left, top);
        float s = size / 24f;
        c.scale(s, s);
        p.setStrokeWidth(stroke);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStyle(g.fill ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
        c.drawPath(g.path, p);
        for (float[] k : g.circles) {
            p.setStyle(k[3] > 0 ? Paint.Style.FILL : Paint.Style.STROKE);
            c.drawCircle(k[0], k[1], k[2], p);
        }
        p.setStyle(Paint.Style.STROKE);
        for (float[] r : g.rects) {
            TMP.set(r[0], r[1], r[0] + r[2], r[1] + r[3]);
            c.drawRoundRect(TMP, r[4], r[4], p);
        }
        c.restore();
    }
}
