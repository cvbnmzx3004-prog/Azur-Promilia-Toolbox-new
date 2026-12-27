package com.azp.defog.mapnav;

import com.azp.defog.vision.Frame;

import java.util.ArrayDeque;

/**
 * 小地图中心金色箭头的朝向（只用于「无地标区域」的航位推算，精度要求不高）：
 *  1. 在小地图圆心附近找金色像素（r 高、g 中高、b 低），取离圆心最近的一个作为种子；
 *  2. 只保留与种子 8 连通的同色像素（避免把旁边的金色任务标记进来）；
 *  3. PCA 找主轴；箭头是「尖头 + 宽尾」的三角形，主轴两侧中垂直宽度窄的那一侧就是箭头指向。
 * 屏幕坐标：0 = 右，+90° = 下（atan2(dy, dx) 的约定）。估计不出来时返回 null，调用方不要猜。
 */
public final class ArrowHeading {

    public static final class Est {
        /** 箭头指向（弧度，屏幕坐标 atan2(dy,dx)） */
        public final double angleRad;
        /** 0~1：像素越多、形状越细长、尖端越明显越高 */
        public final double quality;
        public final int pixels;
        public final double lengthPx;

        Est(double angleRad, double quality, int pixels, double lengthPx) {
            this.angleRad = angleRad; this.quality = quality; this.pixels = pixels; this.lengthPx = lengthPx;
        }
    }

    public static volatile String lastDebug = "";

    private ArrowHeading() { }

    static boolean gold(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r > 170 && g > 130 && b < 140 && (r - b) > 50;
    }

    public static Est estimate(Frame f, MiniMapGeometry geo) {
        if (f == null || f.px == null || geo == null) return null;
        double u = f.srcH / 720.0;
        double cx = geo.cx * u - f.x0, cy = geo.cy * u - f.y0;
        int win = (int) Math.ceil(14 * u);
        int ix0 = Math.max(0, (int) Math.round(cx) - win), ix1 = Math.min(f.w - 1, (int) Math.round(cx) + win);
        int iy0 = Math.max(0, (int) Math.round(cy) - win), iy1 = Math.min(f.h - 1, (int) Math.round(cy) + win);
        if (ix1 < ix0 || iy1 < iy0) return null;
        int side = (win * 2 + 1);
        boolean[] mask = new boolean[side * side];
        int seed = -1;
        double best = 1e9;
        for (int y = iy0; y <= iy1; y++) {
            for (int x = ix0; x <= ix1; x++) {
                if (!gold(f.px[y * f.w + x])) continue;
                int mx = x - (int) Math.round(cx) + win, my = y - (int) Math.round(cy) + win;
                if (mx < 0 || my < 0 || mx >= side || my >= side) continue;
                mask[my * side + mx] = true;
                double d = Math.hypot(x - cx, y - cy);
                if (d <= win && d < best) { best = d; seed = y * f.w + x; }
            }
        }
        if (seed < 0) { lastDebug = "no seed"; return null; }

        // 连通域（只从种子长）
        boolean[] seen = new boolean[side * side];
        int[] pts = new int[side * side];
        int n = 0;
        ArrayDeque<Integer> q = new ArrayDeque<>();
        int sdx = seed % f.w - (int) Math.round(cx) + win;
        int sdy = seed / f.w - (int) Math.round(cy) + win;
        if (sdx < 0 || sdy < 0 || sdx >= side || sdy >= side) return null;
        q.add(sdy * side + sdx);
        seen[sdy * side + sdx] = true;
        while (!q.isEmpty()) {
            int p = q.poll();
            int px = p % side, py = p / side;
            pts[n++] = p;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = px + dx, ny = py + dy;
                    if (nx < 0 || ny < 0 || nx >= side || ny >= side) continue;
                    int ni = ny * side + nx;
                    if (seen[ni] || !mask[ni]) continue;
                    seen[ni] = true;
                    q.add(ni);
                }
            }
        }
        lastDebug = "n=" + n;
        if (n < 12) return null;
        double mx = 0, my = 0;
        for (int k = 0; k < n; k++) { mx += pts[k] % side; my += pts[k] / side; }
        mx /= n; my /= n;
        double cxx = 0, cyy = 0, cxy = 0;
        for (int k = 0; k < n; k++) {
            double dx = (pts[k] % side) - mx, dy = (pts[k] / side) - my;
            cxx += dx * dx; cyy += dy * dy; cxy += dx * dy;
        }
        cxx /= n; cyy /= n; cxy /= n;
        double tr = cxx + cyy, det = cxx * cyy - cxy * cxy;
        double disc = Math.max(0, tr * tr / 4 - det);
        double l1 = tr / 2 + Math.sqrt(disc), l2 = tr / 2 - Math.sqrt(disc);
        lastDebug += String.format(" l1=%.2f l2=%.2f", l1, l2);
        if (l2 <= 1e-6 || l1 <= 0) return null;
        double elong = Math.sqrt(l1 / l2);
        lastDebug += String.format(" elong=%.2f", elong);
        if (elong < 1.25) return null;

        double theta = 0.5 * Math.atan2(2 * cxy, cxx - cyy);
        double ux = Math.cos(theta), uy = Math.sin(theta);
        // 以质心为界，分别统计两半的垂直宽度；窄的一半是尖端方向
        double wNeg = 0, wPos = 0, lenNeg = 0, lenPos = 0;
        int nNeg = 0, nPos = 0;
        for (int k = 0; k < n; k++) {
            double dx = (pts[k] % side) - mx, dy = (pts[k] / side) - my;
            double pr = dx * ux + dy * uy;
            double pp = -dx * uy + dy * ux;
            if (pr < 0) { wNeg += pp * pp; lenNeg += -pr; nNeg++; }
            else { wPos += pp * pp; lenPos += pr; nPos++; }
        }
        lastDebug += " neg=" + nNeg + " pos=" + nPos;
        if (nNeg < 3 || nPos < 3) return null;
        double sdNeg = Math.sqrt(wNeg / nNeg), sdPos = Math.sqrt(wPos / nPos);
        if (Math.max(sdNeg, sdPos) < 1e-6) return null;
        double ratio = Math.min(sdNeg, sdPos) / Math.max(sdNeg, sdPos);
        lastDebug += String.format(" sdNeg=%.2f sdPos=%.2f ratio=%.2f", sdNeg, sdPos, ratio);
        if (ratio > 0.80) return null;              // 两边差不多宽 → 看不出尖头
        double sign = sdNeg < sdPos ? -1 : 1;
        // 顺着窄侧看过去：最尖的点应比宽侧伸得更远，否则形状不像箭头
        double tipLen = sign < 0 ? lenNeg / nNeg : lenPos / nPos;
        double tailLen = sign < 0 ? lenPos / nPos : lenNeg / nNeg;
        lastDebug += String.format(" tip=%.2f tail=%.2f", tipLen, tailLen);
        if (tipLen < tailLen * 0.35) return null;

        double ang = Math.atan2(sign * uy, sign * ux);
        double qual = clamp01((n - 10) / 20.0) * clamp01((elong - 1.2) / 0.6) * clamp01((0.80 - ratio) / 0.25);
        return new Est(ang, qual, n, (lenNeg + lenPos) / n);
    }

    private static double clamp01(double v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }
}
