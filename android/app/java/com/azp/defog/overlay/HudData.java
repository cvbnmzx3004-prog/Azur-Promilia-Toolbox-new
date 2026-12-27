package com.azp.defog.overlay;

import com.azp.defog.stamina.Stamina;
import com.azp.defog.stamina.StaminaMath;
import com.azp.defog.stamina.StaminaState;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * 浮窗体力页要显示的那几行字，由体力状态算出来。纯 Java（只依赖体力的纯 Java 类），可以在电脑上自检。
 * 数据来源和工具里的体力助手页是同一份（StaminaTracker.snapshot()），倒计时 / 回满用同一套 StaminaMath。
 */
public final class HudData {

    /** 状态点：0 没读到过，1 靠恢复推算（读数不是刚读的 / 待确认），2 刚读到（90 秒内） */
    public static final int DOT_NONE = 0, DOT_ESTIMATE = 1, DOT_FRESH = 2;
    public static final long FRESH_MS = 90 * 1000L;

    public boolean known;
    public int cur, cap;
    public String big = "?";          // 大数字 / 按钮上的字
    public String capText = "";       // 「/300」
    public float frac;                // 进度条 0..1
    public String nextText = "--";    // 下一点倒计时
    public String fullText = "--";    // 回满时刻
    public String keyText = "--";     // 晶钥石
    public String hexText = "--";     // 异辉晶钥石
    public int dot = DOT_NONE;

    private HudData() { }

    public static HudData of(StaminaState[] st, long now) {
        return of(st, now, TimeZone.getDefault());
    }

    public static HudData of(StaminaState[] st, long now, TimeZone tz) {
        HudData d = new HudData();
        if (st == null || st.length < Stamina.COUNT) return d;
        StaminaState p = st[Stamina.PRIMORDIAL];
        d.cap = Stamina.cap(Stamina.PRIMORDIAL);
        d.capText = "/" + d.cap;
        if (p != null && p.hasValue()) {
            d.known = true;
            d.cur = StaminaMath.estimate(p, now);
            d.big = String.valueOf(d.cur);
            d.frac = Math.max(0f, Math.min(1f, d.cur / (float) d.cap));
            long next = StaminaMath.nextPointIn(p, now);
            if (next >= 0) d.nextText = (p.phase ? "" : "≤") + StaminaMath.mmss(next);
            else d.nextText = d.cur >= d.cap ? "已满" : "--";
            long full = StaminaMath.fullIn(p, now);
            if (full == 0) d.fullText = "已满";
            else if (full > 0) d.fullText = clock(now + full, now, tz);
            d.dot = (p.seen > 0 && now - p.seen <= FRESH_MS && p.trusted) ? DOT_FRESH : DOT_ESTIMATE;
        }
        d.keyText = weekly(st[Stamina.KEY]);
        d.hexText = weekly(st[Stamina.HEX]);
        return d;
    }

    private static String weekly(StaminaState s) {
        return s != null && s.hasValue() ? String.valueOf(s.value) : "--";
    }

    /** 「今 21:15」「明 06:42」，再往后写「12/14 06:42」 */
    public static String clock(long at, long now, TimeZone tz) {
        Calendar a = Calendar.getInstance(tz);
        a.setTimeInMillis(at);
        long days = dayNumber(at, tz) - dayNumber(now, tz);
        String hm = String.format("%02d:%02d", a.get(Calendar.HOUR_OF_DAY), a.get(Calendar.MINUTE));
        if (days <= 0) return "今 " + hm;
        if (days == 1) return "明 " + hm;
        return (a.get(Calendar.MONTH) + 1) + "/" + a.get(Calendar.DAY_OF_MONTH) + " " + hm;
    }

    /** 该时区下的「第几天」（跨月 / 跨年也正确） */
    private static long dayNumber(long t, TimeZone tz) {
        return Math.floorDiv(t + tz.getOffset(t), 86400000L);
    }

    /** 两份数据显示出来是不是一样（不一样才需要重画） */
    public boolean sameAs(HudData o) {
        return o != null && big.equals(o.big) && capText.equals(o.capText) && nextText.equals(o.nextText)
                && fullText.equals(o.fullText) && keyText.equals(o.keyText) && hexText.equals(o.hexText)
                && dot == o.dot;
    }
}
