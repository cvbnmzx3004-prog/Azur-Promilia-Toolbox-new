package com.azp.defog.stamina;

/**
 * 「游戏进程还在不在」：把 ps 的输出解析成三种结论。纯 Java，不依赖 Android，自检直接跑（见 tools/selftest/CloseTests.java）。
 *
 * 为什么不直接用「前台不是游戏」当「游戏关了」：玩家切去聊天软件、看攻略，游戏只是退到后台，进程还活着，
 * 这时候提醒「游戏已关闭」就是打扰。真正的「关闭」= 游戏的主进程没有了（点了退出 / 从最近任务划掉 / 闪退 / 被系统回收）。
 * 能看到别的应用进程的只有 Shizuku / root（shell 身份），所以这条路只在它们可用时有效。
 *
 * 结论只有三种，而且「没有」比「有」难判断，所以对「没有」格外谨慎：
 *   ALIVE   进程列表里有名字刚好等于游戏包名的进程。找到就是找到，可信。
 *   DEAD    进程列表正常（里面能看到工具自己的进程），但没有游戏的主进程。
 *   UNKNOWN 没拿到列表 / 列表里连工具自己都没有（命令不存在、权限不够、输出被截断）。不能当成「游戏关了」。
 * 只匹配「名字完全等于包名」的主进程：游戏的辅助进程（名字形如 包名:xxx）可能在主进程退出后残留一会儿，不算游戏还在。
 */
public final class ProcProbe {

    private ProcProbe() { }

    public static final int ALIVE = 1;
    public static final int DEAD = 0;
    public static final int UNKNOWN = -1;

    /**
     * 在 Shizuku / root 的 shell 里执行的命令：只要进程名那一列；老系统没有 -o 就退回完整列表（解析按「空白分隔的词」匹配，两种输出都认）。
     */
    public static final String COMMAND = "ps -A -o NAME 2>/dev/null || ps -A 2>/dev/null || ps 2>/dev/null";

    /**
     * @param psOut   ps 的输出（可为 null / 空）
     * @param ownPkg  工具自己的包名（工具自己的进程一定在跑，用它验证「这份列表是完整可信的」）
     * @param games   游戏的包名们（国服 / B 服 / 日服等）
     */
    public static int parse(String psOut, String ownPkg, String[] games) {
        if (psOut == null) return UNKNOWN;
        String[] tok = psOut.split("\\s+");
        boolean own = false;
        for (String t : tok) {
            if (t.length() == 0) continue;
            for (String g : games) {
                if (g.equals(t)) return ALIVE;
            }
            if (ownPkg != null && ownPkg.equals(t)) own = true;
        }
        return own ? DEAD : UNKNOWN;
    }
}
