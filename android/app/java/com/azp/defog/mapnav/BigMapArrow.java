package com.azp.defog.mapnav;

import com.azp.defog.vision.Frame;

/**
 * 在游戏的冒险地图画面里找「角色箭头」（金色、带白边、形状像回旋镖的小标记）。
 *
 * 有了它，校准不再依赖「镜头中心 = 角色」：用户拖动过地图、镜头被地图边缘夹住，都能直接读出角色真正的位置。
 * 判据是真机大地图画面上量出来的（不同地图、缩放、箭头朝向共十余张，数值几乎不变，见 docs/大地图自动校准与识别频率.md）：
 * 连同白边一整块的面积 260~283 u²、金色占 73%~83%、长轴 / 短轴 1.51~1.57、长 29~30 u、宽 18~19 u。
 *
 * 角色在画面之外时，游戏会把同样的箭头钉在屏幕边上指方向（离上下边 100 u），这种不能当位置用 → edge = true。
 * 纯 Java，不依赖 android.*。
 */
public final class BigMapArrow {

    /** 离屏幕边这么近（u）就当成「指方向的箭头」 */
    static final double EDGE_U = 108;

    /** 中心（屏幕像素） */
    public final double x, y;
    /** true = 角色在画面外，箭头只是指方向 */
    public final boolean edge;
    /** 形状偏离标准值多少（越小越像），自检 / 日志用 */
    public final double dev;

    private BigMapArrow(double x, double y, boolean edge, double dev) {
        this.x = x; this.y = y; this.edge = edge; this.dev = dev;
    }

    @Override public String toString() {
        return String.format("箭头(%.0f,%.0f)%s", x, y, edge ? "贴边" : "");
    }

    /** 没找到返回 null；同时有几个像的，取形状最标准的那个 */
    public static BigMapArrow find(Frame f, float[][] masks) {
        if (f == null || f.px == null || f.w != f.srcW || f.h != f.srcH || f.h < 300) return null;
        final int w = f.w, h = f.h;
        final double u = h / 720.0;
        final int[] px = f.px;
        byte[] on = new byte[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int c = px[y * w + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if (r >= 222 && g >= 170 && r >= g && g >= b - 4) on[y * w + x] = 1;
            }
        }
        if (masks != null) for (float[] m : masks) {
            if (m == null || m.length < 4) continue;
            int x0 = Math.max(0, (int) (m[0] * w)), x1 = Math.min(w, (int) Math.ceil(m[2] * w));
            int y0 = Math.max(0, (int) (m[1] * h)), y1 = Math.min(h, (int) Math.ceil(m[3] * h));
            for (int y = y0; y < y1; y++) java.util.Arrays.fill(on, y * w + x0, Math.max(y * w + x0, y * w + x1), (byte) 0);
        }
        final double a0 = 215 * u * u, a1 = 330 * u * u;
        int[] q = new int[w * h];
        BigMapArrow best = null;
        for (int s = 0; s < on.length; s++) {
            if (on[s] != 1) continue;
            int n = 0, head = 0;
            q[n++] = s; on[s] = 2;
            while (head < n) {
                int p = q[head++], x = p % w;
                for (int k = 0; k < 4; k++) {
                    int t = k == 0 ? (x > 0 ? p - 1 : -1) : k == 1 ? (x < w - 1 ? p + 1 : -1) : k == 2 ? p - w : p + w;
                    if (t < 0 || t >= on.length || on[t] != 1) continue;
                    on[t] = 2;
                    q[n++] = t;
                }
            }
            if (n < a0 || n > a1) continue;
            BigMapArrow a = judge(px, w, h, u, q, n);
            if (a != null && (best == null || a.dev < best.dev)) best = a;
        }
        return best;
    }

    private static BigMapArrow judge(int[] px, int w, int h, double u, int[] q, int n) {
        double mx = 0, my = 0;
        int gold = 0;
        for (int i = 0; i < n; i++) {
            mx += q[i] % w; my += q[i] / w;
            int c = px[q[i]];
            if (((c >> 16) & 255) - (c & 255) > 55) gold++;
        }
        mx /= n; my /= n;
        double g = gold / (double) n;
        if (g < 0.60 || g > 0.92) return null;
        double xx = 0, yy = 0, xy = 0;
        for (int i = 0; i < n; i++) {
            double dx = q[i] % w - mx, dy = q[i] / w - my;
            xx += dx * dx; yy += dy * dy; xy += dx * dy;
        }
        double th = 0.5 * Math.atan2(2 * xy, xx - yy), ct = Math.cos(th), st = Math.sin(th);
        double p2 = 0, q2 = 0, p3 = 0, q3 = 0, pa = 0, pb = 0, qa = 0, qb = 0;
        for (int i = 0; i < n; i++) {
            double dx = q[i] % w - mx, dy = q[i] / w - my, p = dx * ct + dy * st, v = dy * ct - dx * st;
            p2 += p * p; q2 += v * v; p3 += p * p * p; q3 += v * v * v;
            pa = Math.min(pa, p); pb = Math.max(pb, p); qa = Math.min(qa, v); qb = Math.max(qb, v);
        }
        p2 /= n; q2 /= n;
        if (q2 < 1e-6) return null;
        double el = Math.sqrt(p2 / q2), sk = Math.abs(p3 / n) / Math.pow(p2, 1.5), sq = Math.abs(q3 / n) / Math.pow(q2, 1.5);
        double len = (pb - pa) / u, wid = (qb - qa) / u;
        if (el < 1.38 || el > 1.70 || len < 26 || len > 33.5 || wid < 15.5 || wid > 21.5 || sk < 0.10 || sk > 0.36 || sq > 0.13) return null;
        double dev = Math.abs(el - 1.54) / 0.08 + Math.abs(g - 0.78) / 0.08 + Math.abs(len - 29.5) / 2 + Math.abs(wid - 18.7) / 1.5
                + Math.abs(n / (u * u) - 268) / 30 + Math.abs(sk - 0.20) / 0.08 + sq / 0.06;
        double m = EDGE_U * u;
        return new BigMapArrow(mx, my, mx < m || my < m || mx > w - 1 - m || my > h - 1 - m, dev);
    }
}
