package com.azp.defog.stamina;

/** 某个资源最后一次“可信读数”的状态。 */
public final class StaminaState {

    public final int kind;
    public int value;
    public long time;          // 锚点时间（毫秒）：恢复推算从这里起算
    public boolean trusted;    // 是否可信（超上限/外部增加后为 false，仅作参考）

    /**
     * time 是不是「恢复点」的真实时刻：亲眼看到过读数 +1 的跳变，才知道恢复点踩在哪一秒。
     * false = 只知道读数的时间，恢复点最晚在 time + 6 分钟之内（界面上的倒计时按「最晚」显示）。
     */
    public boolean phase;

    /** 最近一次被接受的读数及时间。只放内存、不落盘：用来判断两次读数是否挨得够近、读数是不是刚好 +1。 */
    public long seen;
    public int obs;

    public StaminaState(int kind) {
        this.kind = kind;
        this.value = 0;
        this.time = 0;
        this.trusted = false;
        this.phase = false;
        this.seen = 0;
        this.obs = 0;
    }

    public boolean hasValue() { return time > 0; }

    public int cap() { return Stamina.cap(kind); }

    public boolean overCap() { return value > cap(); }

    public StaminaState copy() {
        StaminaState s = new StaminaState(kind);
        s.value = value; s.time = time; s.trusted = trusted;
        s.phase = phase; s.seen = seen; s.obs = obs;
        return s;
    }

    /** 落盘的那部分字段有没有变化（seen / obs 只在内存里，不算） */
    public boolean sameSaved(StaminaState o) {
        return value == o.value && time == o.time && trusted == o.trusted && phase == o.phase;
    }
}
