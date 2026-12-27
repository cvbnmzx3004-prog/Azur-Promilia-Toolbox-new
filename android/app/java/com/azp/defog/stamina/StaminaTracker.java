package com.azp.defog.stamina;

/**
 * 体力状态的唯一持有者（进程内单例，见 StaminaStore.tracker）。
 *
 * 为什么需要它：1.3.0011 里取帧服务和体力页面各自 load 一份、各自整份 save。
 * 服务识别到新读数后，页面里 3 秒内的旧副本再做一次手动录入或「清空」，会把服务刚写的读数盖掉。
 * 现在所有读写都走这里，全部 synchronized；页面只读 snapshot()，不再自己存一份；
 * 内容没变就不写盘（自动监测每几秒一次，没必要每次都写文件）。
 *
 * 另外负责「卡死保护」：校验器丢弃的读数如果连续 RESYNC_AFTER 次读到同一个值（比如离开监测一段时间、
 * 期间打了几关，数字对不上任何规则），按新读数重新起算，标记「待确认」，而不是永远停在旧值上。
 *
 * 纯 Java，没有 android 依赖；存取方式由 Store 接口决定，自检里用内存实现。
 */
public final class StaminaTracker {

    public interface Store {
        void load(StaminaState[] out);
        void save(StaminaState[] st);
    }

    /** 同一个被丢弃的读数连续出现这么多次，就当作真的变了 */
    public static final int RESYNC_AFTER = 3;

    /** 一次读数的处理结果 */
    public static final class Update {
        public final StaminaValidator.Result result;
        public final boolean resynced;      // 被「卡死保护」强制采纳
        public final boolean saved;         // 这次有写盘
        Update(StaminaValidator.Result r, boolean resynced, boolean saved) {
            this.result = r; this.resynced = resynced; this.saved = saved;
        }
        public boolean ok() { return result.ok() || resynced; }
        public String text() { return resynced ? "连续读到同一个无法解释的值，已按新读数处理（待确认）" : result.text(); }
        public String reason() { return result.reason; }
    }

    private final Store store;
    private final StaminaState[] st = new StaminaState[Stamina.COUNT];
    private final int[] pendValue = new int[Stamina.COUNT];
    private final int[] pendCount = new int[Stamina.COUNT];

    public StaminaTracker(Store store) {
        this.store = store;
        for (int i = 0; i < st.length; i++) st[i] = new StaminaState(i);
        store.load(st);
    }

    /** 当前状态的副本，界面随便读 */
    public synchronized StaminaState[] snapshot() {
        StaminaState[] out = new StaminaState[st.length];
        for (int i = 0; i < st.length; i++) out[i] = st[i].copy();
        return out;
    }

    /** 自动识别到的读数 */
    public synchronized Update observe(int kind, int value, long now) {
        StaminaState s = st[kind];
        StaminaState before = s.copy();
        StaminaValidator.Result r = StaminaValidator.offer(s, value, now);
        if (r.ok()) {
            pendCount[kind] = 0;
            return new Update(r, false, saveIfChanged(before, s));
        }
        // 周重置分支可能已经改了状态（校验器先处理跨周再判定）
        boolean saved = saveIfChanged(before, s);
        if (pendCount[kind] > 0 && pendValue[kind] == value) pendCount[kind]++;
        else { pendValue[kind] = value; pendCount[kind] = 1; }
        if (pendCount[kind] >= RESYNC_AFTER) {
            pendCount[kind] = 0;
            s.value = value; s.time = now; s.seen = now; s.obs = value;
            s.trusted = false; s.phase = false;
            store.save(st);
            return new Update(r, true, true);
        }
        return new Update(r, false, saved);
    }

    /**
     * 用户手动录入：先过校验；通过就落盘。
     * 对不上规则时（比如监测中断期间打了几关）也照录，标「待确认」——这是用户亲眼看到的数字，
     * 不能因为规则解释不了就让他永远改不了读数。只有明显荒谬的值（负数、超出 HARD_MAX）才拒绝。
     */
    public synchronized StaminaValidator.Result enter(int kind, int value, long now) {
        StaminaState s = st[kind];
        StaminaState before = s.copy();
        StaminaValidator.Result r = StaminaValidator.offer(s, value, now);
        pendCount[kind] = 0;
        if (!r.ok() && value >= 0 && value <= Stamina.HARD_MAX[kind]) {
            s.value = value; s.time = now; s.seen = now; s.obs = value;
            s.trusted = false; s.phase = false;
            r = new StaminaValidator.Result(StaminaValidator.FORCED, "");
        }
        saveIfChanged(before, s);
        return r;
    }

    /** 清空所有读数 */
    public synchronized void clear() {
        for (int i = 0; i < st.length; i++) {
            st[i] = new StaminaState(i);
            pendCount[i] = 0;
        }
        store.save(st);
    }

    private boolean saveIfChanged(StaminaState before, StaminaState after) {
        if (before.sameSaved(after)) return false;
        store.save(st);
        return true;
    }
}
