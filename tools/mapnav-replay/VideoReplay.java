import com.azp.defog.mapnav.BaseMap;
import com.azp.defog.mapnav.Fix;
import com.azp.defog.mapnav.MapCal;
import com.azp.defog.mapnav.MapTracker;
import com.azp.defog.mapnav.MiniMapGeometry;
import com.azp.defog.mapnav.MiniPresence;
import com.azp.defog.mapnav.Plane;
import com.azp.defog.mapnav.UMap;
import com.azp.defog.vision.Frame;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.nio.file.Files;

/**
 * 用一段实机录像回放「现在线上用的」定位链路（MiniPresence → MapTracker），复现运行日志里的丢失。
 * 画面从标准输入读：ffmpeg 解码、裁出左上角小地图那一块、rgb24。见 run-video.sh。
 *
 *   VideoReplay <底图.8b> <底图边长> <地图id> <裁剪宽> <裁剪高> <整屏宽> <整屏高> <录像帧率> <起始秒> [每隔几帧用一帧=1] [quiet] [起始世界坐标 x,y]
 *
 * 给了起始世界坐标，就像大地图校准过一样从那里开始跟；不给就从零开始全图找。
 * 「每隔几帧用一帧」用来模拟更快的移动：隔 2 帧 = 同样的取帧间隔里走了 2 倍的路（时间戳按没隔过算）。
 */
public class VideoReplay {
    public static void main(String[] a) throws Exception {
        byte[] p8 = Files.readAllBytes(new File(a[0]).toPath());
        int side = Integer.parseInt(a[1]);
        MapCal cal = MapCal.forId(a[2]);
        int w = Integer.parseInt(a[3]), h = Integer.parseInt(a[4]), sw = Integer.parseInt(a[5]), sh = Integer.parseInt(a[6]);
        double fps = Double.parseDouble(a[7]), t0 = Double.parseDouble(a[8]);
        int skip = a.length > 9 ? Integer.parseInt(a[9]) : 1;
        boolean quiet = a.length > 10 && a[10].equals("quiet");
        double ms = cal.basePxPerU(side), upp = 16384.0 / side;
        BaseMap map = new BaseMap(a[2], new Plane(1, 1, new float[1]), ms, -8192, -8192, upp);
        UMap um = UMap.build(p8, side, ms);
        MapTracker tr = new MapTracker(map, um, MiniMapGeometry.DEFAULT);
        if (a.length > 11) {
            String[] q = a[11].split(",");
            tr.seed((Double.parseDouble(q[0]) + 8192) / upp, (Double.parseDouble(q[1]) + 8192) / upp, 1000);
        }
        DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(System.in, 1 << 20));
        byte[] buf = new byte[w * h * 3];
        int n = 0, used = 0, track = 0, absent = 0, dr = 0;
        double lx = Double.NaN, ly = 0, maxStep = 0; long cost = 0, maxCost = 0;
        while (true) {
            try { in.readFully(buf); } catch (EOFException e) { break; }
            int i = n++;
            if (i % skip != 0) continue;
            int[] px = new int[w * h];
            for (int k = 0; k < px.length; k++)
                px[k] = 0xFF000000 | (buf[3 * k] & 255) << 16 | (buf[3 * k + 1] & 255) << 8 | (buf[3 * k + 2] & 255);
            Frame f = new Frame(px, w, h, sw, sh, 0, 0);
            long now = 1000 + (long) (used++ * 1000.0 / fps);
            long c0 = System.nanoTime();
            Fix fx = tr.update(f, now);
            long c = (System.nanoTime() - c0) / 1000000;
            cost += c; maxCost = Math.max(maxCost, c);
            boolean pres = MiniPresence.present(f, MiniMapGeometry.DEFAULT);
            if (!pres) absent++;
            boolean ok = fx.state == Fix.State.TRACKING;
            if (ok) { track++; if (fx.note != null) dr++; }
            double step = ok && !Double.isNaN(lx) ? Math.hypot(fx.worldX - lx, fx.worldY - ly) : Double.NaN;
            if (ok) { lx = fx.worldX; ly = fx.worldY; if (!fx.global && step < 1e9) maxStep = Math.max(maxStep, step); } else lx = Double.NaN;
            if (!quiet) System.out.printf("%7.2fs 箭头%s %-9s %s%n", t0 + i / fps, pres ? "有" : "无", fx.state,
                    ok ? String.format("(%.0f,%.0f) 可信%.2f odo%.2f 底图%.2f 步%.0f%s%s", fx.worldX, fx.worldY, fx.conf, tr.dbgOdo, tr.dbgTrim, step,
                            fx.global ? " [全图找回]" : "", fx.note == null ? "" : " " + fx.note) : String.valueOf(fx.note));
        }
        System.out.printf("== 用了 %d 帧：定位 %d（其中只靠推算 %d），判为没有小地图 %d；相邻帧最大位移 %.0f 世界单位（%.1f u）；单帧耗时 平均 %d ms 最大 %d ms%n",
                used, track, dr, absent, maxStep, maxStep / (ms * upp), used == 0 ? 0 : cost / used, maxCost);
    }
}
