package com.azp.defog.mapnav;

import java.util.Locale;

/**
 * 手动标记的「当天特殊奇波」：一张地图一份，记世界坐标，过了 04:00（游戏日变了）自动作废。
 * 全屏浮窗里长按地图加一个 / 长按已有的去掉；本地底图和联网星图共用同一份。
 * 纯 Java，不依赖 android.*。不可变：改动返回新对象，读的线程不用加锁。
 */
public final class DayMarks {

    public static final int MAX = 60;

    public final long day;
    /** {x0, y0, x1, y1, …} 世界单位 */
    private final double[] xy;

    private DayMarks(long day, double[] xy) { this.day = day; this.xy = xy; }

    public static DayMarks empty(long day) { return new DayMarks(day, new double[0]); }

    public int size() { return xy.length / 2; }
    public double x(int i) { return xy[2 * i]; }
    public double y(int i) { return xy[2 * i + 1]; }

    /** 半径 r（世界单位）内有标记就去掉最近的那个，否则加一个；满了返回自己 */
    public DayMarks toggle(double wx, double wy, double r) {
        int best = -1;
        double bd = r;
        for (int i = 0; i < size(); i++) {
            double d = Math.hypot(x(i) - wx, y(i) - wy);
            if (d <= bd) { bd = d; best = i; }
        }
        if (best < 0 && size() >= MAX) return this;
        double[] a = new double[xy.length + (best < 0 ? 2 : -2)];
        int k = 0;
        for (int i = 0; i < size(); i++) if (i != best) { a[k++] = x(i); a[k++] = y(i); }
        if (best < 0) { a[k++] = wx; a[k] = wy; }
        return new DayMarks(day, a);
    }

    public String serialize() {
        StringBuilder b = new StringBuilder().append(day);
        for (double v : xy) b.append(',').append(String.format(Locale.US, "%.1f", v));
        return b.toString();
    }

    /** 不是 day 这一天的、读不懂的：空 */
    public static DayMarks parse(String s, long day) {
        try {
            String[] p = s.split(",");
            if (Long.parseLong(p[0]) != day || p.length % 2 == 0) return empty(day);
            double[] a = new double[Math.min(p.length - 1, 2 * MAX)];
            for (int i = 0; i < a.length; i++) {
                a[i] = Double.parseDouble(p[i + 1]);
                if (!(Math.abs(a[i]) <= 2 * MapCal.WORLD_HALF)) return empty(day);
            }
            return new DayMarks(day, a);
        } catch (RuntimeException e) {
            return empty(day);
        }
    }
}
