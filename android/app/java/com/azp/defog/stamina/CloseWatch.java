package com.azp.defog.stamina;

/**
 * 「游戏是不是关了」的判断状态机。纯 Java，不依赖 Android；取帧服务每次轮询喂一条观察，它回答「该不该提醒」。
 * 自检见 tools/selftest/CloseTests.java。设计说明见 docs/游戏关闭提醒.md。
 *
 * 要解决的问题：开着浮窗、开着屏幕监测，关了游戏，监测却一直开着（占着屏幕捕获、通知栏常驻）。
 * 关键是分清两件事：
 *   · 游戏退到后台（切去聊天 / 看攻略）——进程还在，不该打扰；
 *   · 游戏关了（点退出 / 划掉 / 闪退 / 被系统回收）——该提醒。
 *
 * 两条证据，硬的优先：
 *   硬证据（要 Shizuku / root）：用 {@link ProcProbe} 看游戏主进程还在不在。连续多次、跨过一小段时间都没有，才算关了，
 *     避免游戏重启 / 更新重进时的一瞬间被当成「关了」。
 *     「没有进程」只有在校准过之后才信：先要看到过一次「有进程」（游戏在前台时，或开监测时游戏已在后台），
 *     证明这台机器上按包名查得到游戏；游戏明明在前台却查不到，说明进程名不对 / 权限看不全，硬证据就不启用，
 *     免得游戏只是在后台就被当成已关闭。
 *   软证据（没有 Shizuku / root，或硬证据不可用）：游戏离开前台连续超过 awayMs 才提醒，并且措辞要说清楚「不确定它关没关」。
 *
 * 其余规则：
 *   · 只有「见过游戏在」之后才会提醒（开监测时游戏本来就没开，不算「关了」）。
 *   · 一轮「在 → 不在」只提醒一次；用户选了「保持开启」，要等游戏再次出现才会重新待命，不会反复打扰。
 *   · 息屏期间不计时、不判断（亮屏后重新计）。
 *   · 前台未知（判断不出）时软计时作废重来。
 */
public final class CloseWatch {

    /** 这一轮看到的前台：游戏 / 工具自己 / 别的应用 / 判断不出 */
    public enum Fg { GAME, SELF, OTHER, UNKNOWN }

    public enum Verdict {
        /** 没事 */
        NONE,
        /** 硬证据：游戏进程没有了 */
        CLOSED,
        /** 软证据：游戏离开前台很久了，不确定关没关 */
        AWAY
    }

    /** 这一轮没有跑进程检查（和 ProcProbe.UNKNOWN「跑了但没结论」区分开） */
    public static final int NO_PROBE = -2;

    public static final class Params {
        /** 「没有游戏进程」要持续这么久、且至少 deadObs 次，才算关了 */
        public long deadConfirmMs = 8000;
        public int deadObs = 2;
        /** 软证据：游戏离开前台这么久才提醒 */
        public long awayMs = 5L * 60 * 1000;
        /** 已经待命：每隔多久查一次进程 */
        public long probeArmedMs = 5000;
        /** 还没待命（没见过游戏）：查得稀一点，只为了发现「游戏其实在后台开着」 */
        public long probeIdleMs = 30000;
        /** 游戏在前台、还没校准：每隔多久试着校准一次，最多 calibMaxTries 次（游戏每次回到前台重新算） */
        public long calibMs = 4000;
        public int calibMaxTries = 3;
    }

    public final Params params;

    private boolean armed;
    private boolean calibrated;
    private boolean prevGame;
    private int calibTries;
    private int lastProbe = ProcProbe.UNKNOWN;
    private long deadSince;
    private int deadCount;
    private long awaySince;

    public CloseWatch() { this(new Params()); }

    public CloseWatch(Params p) { this.params = p; }

    /** 监测（重新）启动：全部清零 */
    public void reset() {
        armed = false;
        calibrated = false;
        prevGame = false;
        calibTries = 0;
        lastProbe = ProcProbe.UNKNOWN;
        deadSince = 0;
        deadCount = 0;
        awaySince = 0;
    }

    public boolean armed() { return armed; }

    public boolean calibrated() { return calibrated; }

    /** 现在有没有硬证据可用（校准过，且最近一次进程检查给出了结论） */
    public boolean hardAvailable() {
        return calibrated && (lastProbe == ProcProbe.ALIVE || lastProbe == ProcProbe.DEAD);
    }

    /**
     * 这一轮要不要跑进程检查、多久跑一次。返回 0 = 不用跑。
     * 调用方自己记「上次跑的时间」，到点再跑（进程检查要执行 shell，不便宜）。
     */
    public long probeEveryMs(Fg fg, boolean screenOn) {
        if (!screenOn) return 0;
        if (fg == Fg.GAME) {
            if (calibrated || calibTries >= params.calibMaxTries) return 0;
            return params.calibMs;
        }
        return armed ? params.probeArmedMs : params.probeIdleMs;
    }

    /**
     * 喂一条观察。
     * @param probe ProcProbe.ALIVE / DEAD / UNKNOWN，或 NO_PROBE（这一轮没跑）
     */
    public Verdict observe(long now, boolean screenOn, Fg fg, int probe) {
        if (!screenOn) {
            // 息屏：不计时、不判断；亮屏后从头计
            awaySince = 0;
            deadSince = 0;
            deadCount = 0;
            return Verdict.NONE;
        }
        if (probe != NO_PROBE) lastProbe = probe;

        if (fg == Fg.GAME) {
            if (!prevGame) calibTries = 0;
            prevGame = true;
            armed = true;
            deadSince = 0;
            deadCount = 0;
            awaySince = 0;
            if (probe == ProcProbe.ALIVE) {
                calibrated = true;
            } else if (probe == ProcProbe.DEAD) {
                calibrated = false;          // 游戏明明在屏幕上，进程检查却说没有：这台机器上这样查不准，硬证据不启用
                calibTries++;
            } else if (probe == ProcProbe.UNKNOWN) {
                calibTries++;
            }
            return Verdict.NONE;
        }
        prevGame = false;

        if (probe == ProcProbe.ALIVE) {      // 游戏在后台开着：待命（用户可能是启动监测时游戏已经在后台）
            calibrated = true;               // 按包名找到了游戏进程：这台机器上这样查得到，「没有」才可信
            armed = true;
            deadSince = 0;
            deadCount = 0;
            awaySince = 0;
            return Verdict.NONE;
        }
        if (!armed) return Verdict.NONE;

        // ---- 硬证据 ----
        if (calibrated && probe == ProcProbe.DEAD) {
            awaySince = 0;
            if (deadSince == 0) deadSince = now;
            deadCount++;
            if (deadCount >= params.deadObs && now - deadSince >= params.deadConfirmMs) return fire(Verdict.CLOSED);
            return Verdict.NONE;
        }
        if (hardAvailable()) {
            // 这一轮没跑检查，沿用上一次的结论：「有」就清掉计数，「没有」的计数保留等下一次检查
            awaySince = 0;
            if (lastProbe == ProcProbe.ALIVE) { deadSince = 0; deadCount = 0; }
            return Verdict.NONE;
        }

        // ---- 软证据 ----
        deadSince = 0;
        deadCount = 0;
        if (fg == Fg.UNKNOWN) {              // 前台判断不出：不知道游戏有没有回来过，计时作废重来（宁可晚提醒，不错提醒）
            awaySince = 0;
            return Verdict.NONE;
        }
        if (awaySince == 0) awaySince = now;
        if (now - awaySince >= params.awayMs) return fire(Verdict.AWAY);
        return Verdict.NONE;
    }

    private Verdict fire(Verdict v) {
        armed = false;
        deadSince = 0;
        deadCount = 0;
        awaySince = 0;
        return v;
    }

    /** 用户选了「保持开启」：本轮不再问，等游戏再次出现才重新待命（fire 已经把 armed 清了，这里只是语义上的入口） */
    public void keep() { armed = false; deadSince = 0; deadCount = 0; awaySince = 0; }
}
