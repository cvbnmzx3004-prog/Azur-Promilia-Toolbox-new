import com.azp.defog.stamina.CloseWatch;
import com.azp.defog.stamina.CloseWatch.Fg;
import com.azp.defog.stamina.CloseWatch.Verdict;
import com.azp.defog.stamina.ProcProbe;

/**
 * 游戏关闭检测的自检：进程列表解析（ProcProbe）+ 判断状态机（CloseWatch）。
 * 状态机按「取帧服务的真实节奏」模拟：每 2 秒轮询一次，进程检查按 probeEveryMs 给的间隔跑。
 * 不覆盖：Shizuku / root 真机上 ps 的输出格式、悬浮窗弹窗本身（要真机）。
 */
final class CloseTests {

    private CloseTests() { }

    private static final String OWN = "com.azp.defog";
    private static final String[] GAMES = {
            "com.manjuu.promilia", "com.manjuu.promilia.bilibili", "com.jimi.azurpromilia", "com.Yostar.AzurpromiliaJP"};

    static void check(boolean ok, String what) { SelfTest.check(ok, what); }

    static void run() {
        probe();
        stateMachine();
        simulated();
    }

    // ------------------------------------------------------------ ProcProbe

    private static void probe() {
        SelfTest.section("游戏关闭：进程列表解析");
        String head = "NAME\nsystem_server\ncom.android.systemui\n" + OWN + "\ncom.android.chrome\n";
        check(ProcProbe.parse(head + "com.manjuu.promilia\n", OWN, GAMES) == ProcProbe.ALIVE, "列表里有游戏主进程 → ALIVE");
        check(ProcProbe.parse(head, OWN, GAMES) == ProcProbe.DEAD, "列表正常、没有游戏 → DEAD");
        check(ProcProbe.parse(head + "com.manjuu.promilia:push\n", OWN, GAMES) == ProcProbe.DEAD,
                "只剩游戏的辅助进程（包名:push）不算游戏还在");
        check(ProcProbe.parse(head + "com.manjuu.promilia.tools\n", OWN, GAMES) == ProcProbe.DEAD,
                "名字只是以游戏包名开头的别的应用不算");
        check(ProcProbe.parse(head + "com.manjuu.promilia.bilibili\n", OWN, GAMES) == ProcProbe.ALIVE, "B 服包名 → ALIVE");
        check(ProcProbe.parse(head + "com.Yostar.AzurpromiliaJP\n", OWN, GAMES) == ProcProbe.ALIVE, "日服包名 → ALIVE");
        check(ProcProbe.parse("NAME\nsystem_server\ncom.android.systemui\n", OWN, GAMES) == ProcProbe.UNKNOWN,
                "列表里连工具自己都没有（输出不完整）→ UNKNOWN，不能当成游戏关了");
        check(ProcProbe.parse("com.manjuu.promilia\n", OWN, GAMES) == ProcProbe.ALIVE, "找到游戏就是找到，不要求同时看到工具自己");
        check(ProcProbe.parse("", OWN, GAMES) == ProcProbe.UNKNOWN, "空输出 → UNKNOWN");
        check(ProcProbe.parse(null, OWN, GAMES) == ProcProbe.UNKNOWN, "null → UNKNOWN");
        check(ProcProbe.parse("ps: not found", OWN, GAMES) == ProcProbe.UNKNOWN, "命令不存在的报错 → UNKNOWN");
        // 老系统没有 -o：完整列表，名字在最后一列
        String full = "USER PID PPID VSZ RSS WCHAN ADDR S NAME\n"
                + "u0_a123 4021 800 1234 567 0 0 S " + OWN + "\n"
                + "u0_a200 5000 800 1234 567 0 0 S com.manjuu.promilia\n";
        check(ProcProbe.parse(full, OWN, GAMES) == ProcProbe.ALIVE, "完整列表格式：认得出游戏进程");
        check(ProcProbe.parse(full.replace("com.manjuu.promilia", "com.other.app"), OWN, GAMES) == ProcProbe.DEAD,
                "完整列表格式：没有游戏 → DEAD");
        check(ProcProbe.parse(head + "\r\ncom.manjuu.promilia\r\n", OWN, GAMES) == ProcProbe.ALIVE, "CRLF 换行也认");
        check(ProcProbe.COMMAND.contains("ps -A"), "命令是 ps -A");
    }

    // ------------------------------------------------------------ CloseWatch：逐步喂

    private static Verdict obs(CloseWatch w, long t, Fg fg, int probe) { return w.observe(t, true, fg, probe); }

    private static void stateMachine() {
        SelfTest.section("游戏关闭：硬证据（进程没有了）");
        CloseWatch w = new CloseWatch();
        long t = 0;
        // 先在游戏里校准
        check(obs(w, t, Fg.GAME, ProcProbe.ALIVE) == Verdict.NONE && w.armed() && w.calibrated(), "游戏在前台 + 有进程：待命并校准");
        // 游戏关了：前台变成桌面，进程没有了
        t += 2000;
        check(obs(w, t, Fg.OTHER, ProcProbe.DEAD) == Verdict.NONE, "第一次看到没有进程：先不提醒");
        check(obs(w, t + 2000, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.NONE, "两次检查之间的轮询不会提前触发");
        check(obs(w, t + 5000, Fg.OTHER, ProcProbe.DEAD) == Verdict.NONE, "5 秒后第二次：还不到 8 秒，不提醒");
        check(obs(w, t + 10000, Fg.OTHER, ProcProbe.DEAD) == Verdict.CLOSED, "10 秒后第三次：连续没有进程 → 提醒（CLOSED）");
        check(!w.armed(), "提醒之后不再待命");
        check(obs(w, t + 15000, Fg.OTHER, ProcProbe.DEAD) == Verdict.NONE, "同一次关闭只提醒一次");
        check(obs(w, t + 600000, Fg.OTHER, ProcProbe.DEAD) == Verdict.NONE, "用户选了保持开启，之后一直不再问");

        // 游戏再次出现：重新待命，再关再提醒
        long u = t + 700000;
        check(obs(w, u, Fg.GAME, CloseWatch.NO_PROBE) == Verdict.NONE && w.armed(), "游戏回到前台：重新待命");
        boolean fired = false;
        for (int i = 0; i < 4 && !fired; i++) fired = obs(w, u + 2000 + i * 5000L, Fg.OTHER, ProcProbe.DEAD) == Verdict.CLOSED;
        check(fired, "再次关闭：再次提醒");

        SelfTest.section("游戏关闭：只是退到后台，不能提醒");
        w = new CloseWatch();
        obs(w, 0, Fg.GAME, ProcProbe.ALIVE);
        boolean any = false;
        for (int i = 1; i <= 720; i++) any |= obs(w, i * 5000L, Fg.OTHER, ProcProbe.ALIVE) != Verdict.NONE;   // 1 小时
        check(!any, "游戏在后台开了 1 小时（进程一直在）：不提醒");
        // 进程检查偶尔失败（查不到）：不能当成关了
        w = new CloseWatch();
        obs(w, 0, Fg.GAME, ProcProbe.ALIVE);
        check(obs(w, 5000, Fg.OTHER, ProcProbe.UNKNOWN) == Verdict.NONE, "进程检查失败（UNKNOWN）：不当成关闭");
        check(!w.hardAvailable(), "检查失败时硬证据不可用，转软证据");
        // 重启的一瞬间
        w = new CloseWatch();
        obs(w, 0, Fg.GAME, ProcProbe.ALIVE);
        obs(w, 5000, Fg.OTHER, ProcProbe.DEAD);
        check(obs(w, 10000, Fg.GAME, ProcProbe.ALIVE) == Verdict.NONE, "只有一次「没有进程」随后又回来（比如游戏重启）：不提醒");
        check(obs(w, 15000, Fg.OTHER, ProcProbe.DEAD) == Verdict.NONE, "计数已重新开始，不会沿用上一次");

        SelfTest.section("游戏关闭：没见过游戏就不算「关了」");
        w = new CloseWatch();
        any = false;
        for (int i = 0; i < 200; i++) any |= obs(w, i * 5000L, Fg.OTHER, ProcProbe.DEAD) != Verdict.NONE;
        check(!any && !w.armed(), "开监测时游戏本来就没开：一直不提醒");
        any = false;
        w = new CloseWatch();
        for (int i = 0; i < 200; i++) any |= obs(w, i * 2000L, Fg.OTHER, CloseWatch.NO_PROBE) != Verdict.NONE;
        check(!any, "没有 Shizuku、游戏也没开：一直不提醒");
        // 开监测时游戏已经在后台：靠「有进程」待命
        w = new CloseWatch();
        check(obs(w, 0, Fg.OTHER, ProcProbe.ALIVE) == Verdict.NONE && w.armed() && w.calibrated(),
                "开监测时游戏已在后台：看到进程就待命并校准");
        fired = false;
        for (int i = 1; i <= 4 && !fired; i++) fired = obs(w, i * 5000L, Fg.OTHER, ProcProbe.DEAD) == Verdict.CLOSED;
        check(fired, "……之后关了也会提醒");

        SelfTest.section("游戏关闭：校准失败时不信「没有进程」");
        w = new CloseWatch();
        obs(w, 0, Fg.GAME, ProcProbe.DEAD);          // 游戏明明在屏幕上，却查不到：进程名不对 / 看不全
        check(!w.calibrated(), "游戏在前台却查不到进程：不校准");
        any = false;
        for (int i = 1; i <= 40; i++) any |= obs(w, i * 5000L, Fg.OTHER, ProcProbe.DEAD) == Verdict.CLOSED;   // 200 秒
        check(!any, "没校准：「没有进程」不会触发硬提醒（游戏在后台时不会被误判）");
        Verdict v = Verdict.NONE;
        for (int i = 41; i <= 80 && v == Verdict.NONE; i++) v = obs(w, i * 5000L, Fg.OTHER, ProcProbe.DEAD);
        check(v == Verdict.AWAY, "没校准：退到按时间判断，离开前台 5 分钟后才提醒（AWAY）");

        SelfTest.section("游戏关闭：软证据（没有 Shizuku / root）");
        w = new CloseWatch();
        obs(w, 0, Fg.GAME, CloseWatch.NO_PROBE);
        any = false;
        for (int i = 1; i < 150; i++) any |= obs(w, i * 2000L, Fg.OTHER, CloseWatch.NO_PROBE) != Verdict.NONE;   // 到 298 秒
        check(!any, "离开前台不到 5 分钟：不提醒");
        check(obs(w, 302000, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.AWAY, "离开前台满 5 分钟：提醒（AWAY）");
        check(obs(w, 304000, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.NONE, "只提醒一次");

        w = new CloseWatch();
        obs(w, 0, Fg.GAME, CloseWatch.NO_PROBE);
        obs(w, 2000, Fg.OTHER, CloseWatch.NO_PROBE);
        obs(w, 200000, Fg.GAME, CloseWatch.NO_PROBE);        // 中途回到游戏：计时清零
        check(obs(w, 202000, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.NONE, "回到过游戏之后重新计时");
        check(obs(w, 450000, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.NONE, "回来后才过了 4 分多：不提醒");
        check(obs(w, 505000, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.AWAY, "回来后满 5 分钟：提醒");

        w = new CloseWatch();
        obs(w, 0, Fg.GAME, CloseWatch.NO_PROBE);
        obs(w, 2000, Fg.OTHER, CloseWatch.NO_PROBE);
        obs(w, 200000, Fg.UNKNOWN, CloseWatch.NO_PROBE);     // 前台判断不出：计时作废
        check(obs(w, 400000, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.NONE, "前台未知期间不算「离开」，之后重新计时");

        w = new CloseWatch();
        obs(w, 0, Fg.GAME, CloseWatch.NO_PROBE);
        obs(w, 2000, Fg.SELF, CloseWatch.NO_PROBE);
        check(obs(w, 305000, Fg.SELF, CloseWatch.NO_PROBE) == Verdict.AWAY, "回到工具界面也算离开游戏：满 5 分钟提醒");

        SelfTest.section("游戏关闭：息屏不计时");
        w = new CloseWatch();
        obs(w, 0, Fg.GAME, CloseWatch.NO_PROBE);
        obs(w, 2000, Fg.OTHER, CloseWatch.NO_PROBE);
        obs(w, 240000, Fg.OTHER, CloseWatch.NO_PROBE);        // 4 分钟
        check(w.observe(250000, false, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.NONE, "息屏：不判断");
        check(w.observe(3600000, false, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.NONE, "息屏 1 小时：不判断");
        check(obs(w, 3602000, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.NONE, "亮屏后从头计，不会一亮屏就提醒");
        check(obs(w, 3910000, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.AWAY, "亮屏满 5 分钟才提醒");
        // 息屏期间进程死了（被系统回收）：亮屏后照样查
        w = new CloseWatch();
        obs(w, 0, Fg.GAME, ProcProbe.ALIVE);
        w.observe(5000, false, Fg.OTHER, ProcProbe.DEAD);
        check(w.observe(10000, false, Fg.OTHER, ProcProbe.DEAD) == Verdict.NONE, "息屏时即便喂了检查结果也不触发");
        fired = false;
        for (int i = 0; i < 4 && !fired; i++) fired = obs(w, 20000 + i * 5000L, Fg.OTHER, ProcProbe.DEAD) == Verdict.CLOSED;
        check(fired, "亮屏后继续确认，仍然没有进程 → 提醒");

        SelfTest.section("游戏关闭：Shizuku 中途失效，退回软证据");
        w = new CloseWatch();
        obs(w, 0, Fg.GAME, ProcProbe.ALIVE);
        obs(w, 5000, Fg.OTHER, ProcProbe.UNKNOWN);
        any = false;
        for (int i = 1; i < 140; i++) any |= obs(w, 5000 + i * 2000L, Fg.OTHER, CloseWatch.NO_PROBE) != Verdict.NONE;
        check(!any, "Shizuku 失效后也要满 5 分钟才提醒");
        check(obs(w, 5000 + 150 * 2000L, Fg.OTHER, CloseWatch.NO_PROBE) == Verdict.AWAY, "满 5 分钟 → AWAY");

        SelfTest.section("游戏关闭：进程检查的节奏");
        w = new CloseWatch();
        check(w.probeEveryMs(Fg.GAME, true) == w.params.calibMs, "游戏在前台、没校准：试着校准");
        check(w.probeEveryMs(Fg.OTHER, true) == w.params.probeIdleMs, "没见过游戏：查得稀");
        check(w.probeEveryMs(Fg.OTHER, false) == 0, "息屏：不查");
        obs(w, 0, Fg.GAME, ProcProbe.ALIVE);
        check(w.probeEveryMs(Fg.GAME, true) == 0, "游戏在前台、已校准：不查");
        check(w.probeEveryMs(Fg.OTHER, true) == w.params.probeArmedMs, "待命：每 5 秒查");
        w = new CloseWatch();
        for (int i = 0; i < 3; i++) obs(w, i * 4000L, Fg.GAME, ProcProbe.DEAD);
        check(w.probeEveryMs(Fg.GAME, true) == 0, "连续 3 次校准失败：本次不再试，别白白执行 shell");
        obs(w, 20000, Fg.OTHER, CloseWatch.NO_PROBE);
        obs(w, 30000, Fg.GAME, CloseWatch.NO_PROBE);
        check(w.probeEveryMs(Fg.GAME, true) == w.params.calibMs, "游戏重新回到前台：校准次数重新算");
        w.reset();
        check(!w.armed() && !w.calibrated(), "reset：待命和校准都清掉");
    }

    // ------------------------------------------------------------ 按真实节奏模拟

    /**
     * 模拟一整段：0～closeAt 在游戏里，closeAt 起前台变成桌面，进程在 closeAt+1 秒消失；
     * 每 2 秒轮询一次，进程检查按 probeEveryMs 的间隔（要 Shizuku 才查）。返回提醒的时刻（毫秒），没提醒返回 -1。
     */
    private static long simulate(boolean shizuku, long closeAt, boolean killProcess, long end) {
        CloseWatch w = new CloseWatch();
        long lastProbe = 0;
        for (long t = 0; t <= end; t += 2000) {
            Fg fg = t < closeAt ? Fg.GAME : Fg.OTHER;
            boolean alive = !killProcess || t < closeAt + 1000;
            int probe = CloseWatch.NO_PROBE;
            long every = w.probeEveryMs(fg, true);
            if (shizuku && every > 0 && t - lastProbe >= every) {
                lastProbe = t;
                probe = alive ? ProcProbe.ALIVE : ProcProbe.DEAD;
            }
            if (w.observe(t, true, fg, probe) != Verdict.NONE) return t;
        }
        return -1;
    }

    private static void simulated() {
        SelfTest.section("游戏关闭：按取帧服务的真实节奏模拟");
        long t1 = simulate(true, 60000, true, 3600000);
        check(t1 >= 60000 + 8000 && t1 <= 60000 + 20000, "有 Shizuku、游戏退出：关闭后 8～20 秒内提醒（实际 " + (t1 < 0 ? "未提醒" : (t1 - 60000) / 1000 + " 秒") + "）");
        long t2 = simulate(true, 60000, false, 3600000);
        check(t2 == -1, "有 Shizuku、游戏只是退到后台（进程还在）：1 小时内都不提醒");
        long t3 = simulate(false, 60000, true, 3600000);
        check(t3 >= 60000 + 300000 && t3 <= 60000 + 304000, "没有 Shizuku、游戏退出：5 分钟后提醒（实际 " + (t3 < 0 ? "未提醒" : (t3 - 60000) / 1000 + " 秒") + "）");
    }
}
