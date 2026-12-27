package com.azp.defog.stamina;

/** 三种资源（原初之流 / 晶钥石 / 异辉晶钥石）的常量与规则表。 */
public final class Stamina {

    public static final int PRIMORDIAL = 0;   // 原初之流（日常体力）
    public static final int KEY = 1;          // 晶钥石（周常）
    public static final int HEX = 2;          // 异辉晶钥石（周常，不可超上限）
    public static final int COUNT = 3;

    public static final String[] NAMES = {"原初之流", "晶钥石", "异辉晶钥石"};
    public static final String[] SHORT = {"原初", "晶钥", "异辉"};

    public static final int[] CAPS = {300, 10, 5};

    /** 单次消耗档位 */
    public static final int[][] COSTS = {
            {30, 40, 60, 80, 90, 120},
            {1, 2, 3},
            {1, 2, 3}
    };

    /** 荒谬值上限（只用来挡 OCR 错误，不代表游戏上限） */
    public static final int[] HARD_MAX = {9999, 999, 99};

    public static final long POINT_MS = 6 * 60 * 1000L;   // 每 6 分钟 1 点

    private Stamina() { }

    public static int cap(int kind) { return CAPS[kind]; }

    public static boolean hasRecovery(int kind) { return kind == PRIMORDIAL; }

    public static boolean hasWeeklyReset(int kind) { return kind == KEY || kind == HEX; }

    public static boolean canExceed(int kind) { return kind != HEX; }

    public static boolean isCost(int kind, int delta) {
        for (int c : COSTS[kind]) if (c == delta) return true;
        return false;
    }
}