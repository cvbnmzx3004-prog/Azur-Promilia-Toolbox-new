package com.azp.defog.mapnav;

import com.azp.defog.vision.Frame;

/**
 * 一帧小地图，重采样成「1 像素 = 1u」的小方图（u = 屏幕高 / 720）并做带掩码的高通，结果是 8 位有符号整数。
 *
 * 和旧的 Template 的区别：
 *   · 高通半径 12u（旧的 5u）。5u 只剩细线，飞行时大片森林 + 湖岸的画面几乎没有信息；
 *     12u 保留湖岸、林地边界这类中尺度结构（实录里全部 6 段的单帧命中率都不低于旧值）。
 *   · 高通只在圆盘内部做平均，圆盘外面的游戏画面、白色图标不会渗进来。
 *   · 全部整数，匹配时没有浮点转换。
 */
public final class MiniView {

    /** 采样半径 / 匹配半径 / 中心箭头半径（u） */
    public static final int R = 61, MATCH_R = 58, ARROW_R = 11;
    public static final int SIDE = 2 * R + 1;
    /** 高通半径（u），底图用同一个值（见 UMap） */
    public static final int HP = 12;

    /** 高通后的亮度；mask 为 false 的位置是 0 */
    public final byte[] v = new byte[SIDE * SIDE];
    public final boolean[] mask = new boolean[SIDE * SIDE];
    /** 有效点数、纹理强度（高通后的标准差） */
    public int n;
    public double sigma;

    private MiniView() { }

    /** 帧范围没盖住圆盘返回 null */
    public static MiniView from(Frame f, MiniMapGeometry g) {
        if (f == null || f.px == null) return null;
        final double u = f.srcH / 720.0;
        final double cx = g.cx * u - f.x0, cy = g.cy * u - f.y0;
        if (cx - R * u < 0 || cy - R * u < 0 || cx + R * u >= f.w - 1 || cy + R * u >= f.h - 1) return null;
        MiniView m = new MiniView();
        final int S = SIDE;
        final float[] lum = new float[S * S];
        final boolean[] ok = new boolean[S * S];
        final int[] px = f.px;
        // 每个 u 取覆盖它的方块平均（1080p 时 1u = 1.5 像素 → 2×2）
        final int k = Math.max(1, (int) Math.ceil(u - 0.01));
        final double off = (k - 1) / 2.0;
        for (int j = 0; j < S; j++) {
            for (int i = 0; i < S; i++) {
                int dx = i - R, dy = j - R;
                if (dx * dx + dy * dy > R * R) continue;
                int x0 = (int) Math.round(cx + dx * u - off), y0 = (int) Math.round(cy + dy * u - off);
                int s = 0, mn = 255;
                for (int b = 0; b < k; b++) {
                    int row = (y0 + b) * f.w + x0;
                    for (int a = 0; a < k; a++) {
                        int c = px[row + a], r = (c >> 16) & 255, gr = (c >> 8) & 255, bl = c & 255;
                        s += 77 * r + 150 * gr + 29 * bl;
                        int q = Math.min(r, Math.min(gr, bl));
                        if (q < mn) mn = q;
                    }
                }
                int o = j * S + i;
                lum[o] = s / (256f * k * k);
                ok[o] = mn < 205 && dx * dx + dy * dy >= ARROW_R * ARROW_R;      // 白色图标、中心箭头不用
            }
        }
        // 白色图标外扩 1 格（抗锯齿边）
        boolean[] ok2 = ok.clone();
        for (int j = 1; j < S - 1; j++) for (int i = 1; i < S - 1; i++) {
            int o = j * S + i;
            if (ok[o] && !(ok[o - 1] && ok[o + 1] && ok[o - S] && ok[o + S])
                    && (i - R) * (i - R) + (j - R) * (j - R) < (R - 2) * (R - 2)) ok2[o] = false;
        }
        // 带权积分图 → 圆盘内的盒式平均
        final int W = S + 1;
        final float[] is = new float[W * W];
        final int[] in = new int[W * W];
        for (int j = 0; j < S; j++) {
            float rs = 0; int rn = 0;
            for (int i = 0; i < S; i++) {
                int o = j * S + i;
                if (ok2[o]) { rs += lum[o]; rn++; }
                is[(j + 1) * W + i + 1] = is[j * W + i + 1] + rs;
                in[(j + 1) * W + i + 1] = in[j * W + i + 1] + rn;
            }
        }
        long sum = 0, sq = 0; int n = 0;
        for (int j = 0; j < S; j++) {
            int a0 = Math.max(0, j - HP), a1 = Math.min(S, j + HP + 1);
            for (int i = 0; i < S; i++) {
                int o = j * S + i, dx = i - R, dy = j - R;
                if (!ok2[o] || dx * dx + dy * dy > MATCH_R * MATCH_R) continue;
                int b0 = Math.max(0, i - HP), b1 = Math.min(S, i + HP + 1);
                int c = in[a1 * W + b1] - in[a0 * W + b1] - in[a1 * W + b0] + in[a0 * W + b0];
                float t = is[a1 * W + b1] - is[a0 * W + b1] - is[a1 * W + b0] + is[a0 * W + b0];
                int q = Math.round((lum[o] - t / c) * UMap.GAIN);
                q = q > 127 ? 127 : q < -127 ? -127 : q;
                m.v[o] = (byte) q; m.mask[o] = true;
                sum += q; sq += q * q; n++;
            }
        }
        m.n = n;
        m.sigma = n < 1000 ? 0 : Math.sqrt(Math.max(0, sq / (double) n - (sum / (double) n) * (sum / (double) n))) / UMap.GAIN;
        return m;
    }
}
