package com.azp.defog.vision;

/**
 * 把整屏缩略图变成「48×27 格、每格一个平均色」的界面特征。
 *
 * 认界面不需要看清字，只要知道「哪里亮、哪里暗、哪里是什么颜色」：
 * 委托界面左边那位角色、编队界面底部黄色的「开始委托」按钮、结算弹窗的白色大卡片，这些固定的大块颜色就够了。
 * 一帧只有 1296 格 × 3 个数，比较一次不到 1 毫秒；真正花时间的是取帧，不是这里。
 *
 * 纯 Java，没有 android 依赖。
 */
public final class SceneGrid {

    private SceneGrid() { }

    public static final int GW = 48, GH = 27, N = GW * GH;

    /** 缩略图宽度：400 左右（1612 宽的屏幕每 4 个点取 1 个，2400 宽的每 6 个取 1 个） */
    public static final int SAMPLE_W = 400;

    /** 缩略图 → 每格平均色（r, g, b 依次排列，长度 N×3） */
    public static byte[] cells(Frame small) {
        int w = small.w, h = small.h;
        byte[] out = new byte[N * 3];
        int[] px = small.px;
        if (w <= 0 || h <= 0 || px.length < w * h) return out;
        for (int j = 0; j < GH; j++) {
            int y0 = Math.min(h - 1, j * h / GH);
            int y1 = Math.min(h, Math.max(y0 + 1, (j + 1) * h / GH));
            for (int i = 0; i < GW; i++) {
                int x0 = Math.min(w - 1, i * w / GW);
                int x1 = Math.min(w, Math.max(x0 + 1, (i + 1) * w / GW));
                long r = 0, g = 0, b = 0;
                int n = 0;
                for (int y = y0; y < y1; y++) {
                    int o = y * w;
                    for (int x = x0; x < x1; x++) {
                        int p = px[o + x];
                        r += (p >> 16) & 0xFF;
                        g += (p >> 8) & 0xFF;
                        b += p & 0xFF;
                        n++;
                    }
                }
                int k = (j * GW + i) * 3;
                out[k] = (byte) (r / n);
                out[k + 1] = (byte) (g / n);
                out[k + 2] = (byte) (b / n);
            }
        }
        return out;
    }

    /**
     * 把「被别的东西盖住的区域」换成格子屏蔽表：矩形用占屏幕宽 / 高的比例 {左,上,右,下}，碰到的格子都算被盖住。
     * 浮窗会和游戏画面一起被截进来，认界面时这些格子的颜色不是游戏的，要跳过。rects 为空返回 null（= 不屏蔽）。
     */
    public static boolean[] maskOf(float[][] rects) {
        if (rects == null || rects.length == 0) return null;
        boolean[] m = new boolean[N];
        boolean any = false;
        for (float[] r : rects) {
            if (r == null || r.length < 4) continue;
            int i0 = (int) Math.floor(r[0] * GW), i1 = (int) Math.ceil(r[2] * GW) - 1;
            int j0 = (int) Math.floor(r[1] * GH), j1 = (int) Math.ceil(r[3] * GH) - 1;
            i0 = Math.max(0, i0); j0 = Math.max(0, j0);
            i1 = Math.min(GW - 1, i1); j1 = Math.min(GH - 1, j1);
            for (int j = j0; j <= j1; j++) {
                for (int i = i0; i <= i1; i++) { m[j * GW + i] = true; any = true; }
            }
        }
        return any ? m : null;
    }

    /** 屏幕宽高比 × 1000（2.24 → 2240），用来区分不同比例的屏幕：界面在不同比例下的排版不一样 */
    public static int aspect(int srcW, int srcH) {
        return srcH <= 0 ? 0 : Math.round(1000f * srcW / srcH);
    }

    /** 两个宽高比相差在 4% 以内，视为同一种屏幕 */
    public static boolean sameAspect(int a, int b) {
        if (a <= 0 || b <= 0) return false;
        return Math.abs(a - b) <= Math.max(a, b) * 0.04;
    }

    static int v(byte[] c, int k) {
        return c[k] & 0xFF;
    }

    /** 某一格和另一份特征同一格的最大通道差 */
    static int diff(byte[] a, byte[] b, int cell) {
        int k = cell * 3;
        int d0 = Math.abs(v(a, k) - v(b, k));
        int d1 = Math.abs(v(a, k + 1) - v(b, k + 1));
        int d2 = Math.abs(v(a, k + 2) - v(b, k + 2));
        return Math.max(d0, Math.max(d1, d2));
    }
}
