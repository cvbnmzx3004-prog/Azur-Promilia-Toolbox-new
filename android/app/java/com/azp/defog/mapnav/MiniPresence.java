package com.azp.defog.mapnav;

import com.azp.defog.vision.Frame;

/**
 * 小地图此刻在不在屏幕上：看圆心有没有那支金色的玩家箭头。满足下面任意一条就算在：
 *
 *   1. 宽松金色：箭头圆内占 9%~40%、外圈 < 22%。对绿地 / 水面 / 夜景有效（8 段实录：圆内 16%~22%、外圈 0~6%）；
 *   2. 亮金色：箭头本体是 (250, 213, 125) 左右的亮金，农田 / 沙地是 (185, 158, 96) 左右的土黄，宽松金色分不开这两种。
 *      2026-12-23 弗利斯飞行实录：飞进金色农田后宽松金色外圈占到 23%~30%，规则 1 判成「小地图不在屏幕上」，
 *      定位在可信度 100% 的时候被直接停掉 20 秒；同一批帧里亮金色在圆内稳定 11%~18%、外圈 ≤ 0.2%。
 *
 * 菜单 / 大地图 / 加载画面：圆内要么没有金色，要么整片都金黄，两条都不满足。
 * 这里只是第一道判断；MapTracker 在已经跟踪住的时候还会用「和上一帧 / 和底图像不像」复核，不会单凭箭头颜色停下。
 */
public final class MiniPresence {
    private MiniPresence() { }

    public static boolean present(Frame f, MiniMapGeometry g) {
        final double u = f.srcH / 720.0, cx = g.cx * u - f.x0, cy = g.cy * u - f.y0;
        int in = 0, inGold = 0, inBright = 0, out = 0, outGold = 0, outBright = 0;
        for (int dy = -22; dy <= 22; dy++) for (int dx = -22; dx <= 22; dx++) {
            int d = dx * dx + dy * dy;
            boolean inner = d <= 100, outer = d > 225 && d <= 484;
            if (!inner && !outer) continue;
            int x = (int) Math.round(cx + dx * u), y = (int) Math.round(cy + dy * u);
            if (x < 0 || y < 0 || x >= f.w || y >= f.h) continue;
            int c = f.px[y * f.w + x], r = (c >> 16) & 255, gr = (c >> 8) & 255, b = c & 255;
            boolean gold = r > 190 && gr > 140 && b < 170 && r - b > 60 && r >= gr - 10;
            boolean bright = r > 228 && gr > 170 && b < 190 && r - b > 55 && r >= gr;
            if (inner) { in++; if (gold) inGold++; if (bright) inBright++; }
            else { out++; if (gold) outGold++; if (bright) outBright++; }
        }
        if (in == 0 || out == 0) return false;
        double a = inGold / (double) in, o = outGold / (double) out;
        if (a >= 0.09 && a <= 0.40 && o < 0.22) return true;
        double ab = inBright / (double) in, ob = outBright / (double) out;
        return ab >= 0.07 && ab <= 0.32 && ob < 0.06;
    }
}
