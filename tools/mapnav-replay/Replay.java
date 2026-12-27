import com.azp.defog.mapnav.BaseMap;
import com.azp.defog.mapnav.FogMap;
import com.azp.defog.mapnav.FogRender;
import com.azp.defog.mapnav.FogTracker;
import com.azp.defog.mapnav.MapCal;
import com.azp.defog.mapnav.Fix;
import com.azp.defog.mapnav.Locator;
import com.azp.defog.mapnav.MiniMapGeometry;
import com.azp.defog.mapnav.Plane;
import com.azp.defog.mapnav.Template;
import com.azp.defog.mapnav.Zncc;
import com.azp.defog.vision.Frame;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Arrays;

/**
 * 在电脑上用真实截图 / 视频抽帧回放定位核心（只读文件，不碰手机和游戏）。
 *
 *   proxy  <大地图截图> <小地图截图>...   把游戏里「展开的大地图」截图当临时底图，验证比例标定和定位
 *   odo    <帧目录> <每帧间隔秒>          帧间里程计：用上一帧的小地图当底图，量相邻帧的位移（单位 u），
 *                                         同时做正反向一致性检查——不需要底图，用来检验匹配在真实画面（图标、视野扇形、日夜）上稳不稳
 *
 * 用法见 tools/mapnav-replay/run.sh。
 */
public class Replay {

    static Frame load(String path) throws Exception {
        BufferedImage im = ImageIO.read(new File(path));
        int w = im.getWidth(), h = im.getHeight();
        int[] px = new int[w * h];
        im.getRGB(0, 0, w, h, px, 0, w);
        return Frame.whole(px, w, h);
    }

    public static void main(String[] a) throws Exception {
        if (a.length < 2) { System.out.println("用法见源码头部"); return; }
        if (a[0].equals("proxy")) proxy(a);
        else if (a[0].equals("odo")) odo(a[1], Double.parseDouble(a[2]));
        else if (a[0].equals("real")) real(a);
        else if (a[0].equals("calib")) calib(a);
        else if (a[0].equals("glob")) glob(a);
        else if (a[0].equals("mix")) mix(a);
        else if (a[0].equals("fog")) fog(a);
    }

    // ---- 真底图 ----
    static Plane loadPlane(String path) throws Exception {
        Frame b = load(path);
        return Plane.fromArgb(b.px, b.w, b.h);
    }

    /**
     * glob <底图.png> <每像素世界单位> <mmScale> <帧目录> <self|none>：
     * 每一帧都新建一个关掉全部门槛的定位器做一次全图搜索，打印 得分 / 去图标后得分 / 领先 / 旁瓣比 和位置。
     * self：先用正常门槛逐帧跟踪一遍当「真值」，再标出每帧全图结果是否落在真值 2u 之内（=真匹配 / 假匹配）；
     * none：这套帧不属于这张底图（拿别的地图当底图），所有结果都算假匹配。用来画真假候选的得分分布，定全图门槛。
     */
    static void glob(String[] a) throws Exception {
        Plane plane = loadPlane(a[1]);
        double upp = Double.parseDouble(a[2]);
        double ms = Double.parseDouble(a[3]);
        File[] fs = new File(a[4]).listFiles((d, n) -> n.endsWith(".jpg"));
        Arrays.sort(fs);
        boolean self = a[5].equals("self");
        MiniMapGeometry g = MiniMapGeometry.DEFAULT;
        BaseMap map = new BaseMap("glob", plane, ms, -8192, -8192, upp);
        Locator truth = new Locator(map, g);
        long t = 0;
        for (int i = 0; i < fs.length; i++) {
            Frame fr = load(fs[i].getPath());
            double tx = Double.NaN, ty = Double.NaN;
            if (self) {
                Fix fx = truth.update(fr, t);
                t += 1000;
                if (fx.state == Fix.State.TRACKING) { tx = fx.x; ty = fx.y; }
            }
            Locator l = new Locator(map, g);
            l.params.acceptGlobal = -9; l.params.minMargin = -9; l.params.psrGlobal = -9; l.params.acceptGlobalTrim = -9;
            Fix fx = l.update(fr, 0);
            double[] d = l.lastGlobal;
            String verdict;
            if (fx.state != Fix.State.TRACKING) verdict = "无候选";
            else if (!self) verdict = "假";
            else if (Double.isNaN(tx)) verdict = "无真值";
            else verdict = Math.hypot(fx.x - tx, fx.y - ty) / ms <= 2.0 ? "真" : "假(偏 " + String.format("%.0f", Math.hypot(fx.x - tx, fx.y - ty) / ms) + "u)";
            System.out.printf("  %s  %s  得分 %.3f 去图标后 %.3f 领先 %.3f 旁瓣比 %.1f%n", fs[i].getName(), verdict, d[0], d[1], d[2], d[3]);
        }
    }

    /**
     * mix <底图.png> <每像素世界单位> <mmScale> <A帧目录> <B帧目录>：先用 A 的第 1 帧锁定位置，然后把 B 的每一帧（内容和这张底图对不上，
     * 比如换成别的地图、过场、室内）当作后续帧喂给局部跟踪，看有没有被错误接受——测「已经锁定之后」的误报。
     */
    static void mix(String[] a) throws Exception {
        Plane plane = loadPlane(a[1]);
        double upp = Double.parseDouble(a[2]);
        double ms = Double.parseDouble(a[3]);
        File[] fa = new File(a[4]).listFiles((d, n) -> n.endsWith(".jpg"));
        File[] fb = new File(a[5]).listFiles((d, n) -> n.endsWith(".jpg"));
        Arrays.sort(fa); Arrays.sort(fb);
        MiniMapGeometry g = MiniMapGeometry.DEFAULT;
        BaseMap map = new BaseMap("mix", plane, ms, -8192, -8192, upp);
        Locator loc = new Locator(map, g);
        if (a.length > 6) loc.params.acceptLocal = Double.parseDouble(a[6]);
        if (a.length > 7) loc.params.psrLocal = Double.parseDouble(a[7]);
        Fix f0 = loc.update(load(fa[0].getPath()), 0);
        System.out.println("  锁定：" + f0.state + " 世界(" + String.format("%.0f, %.0f", f0.worldX, f0.worldY) + ")");
        long t = 1000;
        int acc = 0;
        for (File f : fb) {
            Fix fx = loc.update(load(f.getPath()), t);
            t += 1000;
            boolean ok = fx.state == Fix.State.TRACKING;
            if (ok) acc++;
            System.out.printf("  %s  %s  %s%n", f.getName(), fx.state, ok ? String.format("%s 世界(%.0f, %.0f) 得分 %.3f/%.3f 领先 %.2f", fx.global ? "全图" : "局部", fx.worldX, fx.worldY, fx.score, fx.scoreTrim, fx.margin) : String.valueOf(fx.note));
        }
        System.out.println("== 错误帧 " + fb.length + " 张，被接受 " + acc + " 张");
    }

    /**
     * fog <底图.png> <底图每像素世界单位> <mmScale> <帧目录> <地图id xinaya|fulisi> <输出.png> [每帧间隔秒]
     * 用真实实录帧定位 → 喂迷雾 → 把「显示的雾」和「真实覆盖」并排画在底图上（左：显示，右：真实覆盖）。
     * 白线是定位出的路径，金点是角色当前位置，青色十字和圆是显示圆的圆心 / 边界。
     */
    static void fog(String[] a) throws Exception {
        Plane plane = loadPlane(a[1]);
        double upp = Double.parseDouble(a[2]);
        double ms = Double.parseDouble(a[3]);
        File[] fs = new File(a[4]).listFiles((d, n) -> n.endsWith(".jpg"));
        Arrays.sort(fs);
        MapCal cal = MapCal.forId(a[5]);
        double dt = a.length > 7 ? Double.parseDouble(a[7]) : 1.0;
        Frame bf = load(a[1]);
        MiniMapGeometry g = MiniMapGeometry.DEFAULT;
        BaseMap map = new BaseMap("fog", plane, ms, -8192, -8192, upp);
        Locator loc = new Locator(map, g);
        FogMap fm = new FogMap(cal, 4);
        FogTracker tr = new FogTracker(cal, fm);
        long t = 0;
        java.util.List<double[]> path = new java.util.ArrayList<double[]>();
        for (File f : fs) {
            Fix fx = loc.update(load(f.getPath()), t);
            tr.onFix(fx, t);
            if (fx.state == Fix.State.TRACKING) path.add(new double[]{fx.worldX, fx.worldY});
            t += (long) (dt * 1000);
        }
        double[] last = path.get(path.size() - 1);
        double lagX = tr.lagX(), lagY = tr.lagY();
        double r = cal.metersToUnits(100);
        int W = 560, H = 560;
        double vu = r * 2.6 / W;                 // 每像素世界单位
        double cx = (path.get(0)[0] + last[0]) / 2, cy = (path.get(0)[1] + last[1]) / 2;
        System.out.printf("路径 %d 个定位点，总长约 %.0f 米；显示圆心离角色 %.1f 米；真实覆盖 %.0f 平方米，显示 %.0f 平方米%n", path.size(),
                cal.unitsToMeters(pathLen(path)), cal.unitsToMeters(Math.hypot(last[0] - lagX, last[1] - lagY)),
                fm.erasedAreaM2(FogMap.Layer.SEEN), fm.erasedAreaM2(FogMap.Layer.SHOWN));
        BufferedImage out = new BufferedImage(W * 2 + 8, H, BufferedImage.TYPE_INT_RGB);
        for (int panel = 0; panel < 2; panel++) {
            int[] px = new int[W * H];
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++) {
                    double wx = cx + (x - (W - 1) / 2.0) * vu, wy = cy + (y - (H - 1) / 2.0) * vu;
                    int bx = (int) ((wx + 8192) / upp), by = (int) ((wy + 8192) / upp);
                    px[y * W + x] = bx >= 0 && by >= 0 && bx < bf.w && by < bf.h ? 0xFF000000 | bf.px[by * bf.w + bx] : 0xFF000000;
                }
            int[] fog = new int[W * H];
            FogRender.render(fm, panel == 0 ? FogMap.Layer.SHOWN : FogMap.Layer.SEEN, fog, W, H, cx, cy, vu, 0x0A1018, 200);
            FogRender.over(px, fog);
            BufferedImage im = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
            im.setRGB(0, 0, W, H, px, 0, W);
            java.awt.Graphics2D g2 = im.createGraphics();
            g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(java.awt.Color.WHITE);
            g2.setStroke(new java.awt.BasicStroke(2f));
            for (int i = 1; i < path.size(); i++)
                g2.drawLine((int) ((path.get(i - 1)[0] - cx) / vu + W / 2.0), (int) ((path.get(i - 1)[1] - cy) / vu + H / 2.0),
                        (int) ((path.get(i)[0] - cx) / vu + W / 2.0), (int) ((path.get(i)[1] - cy) / vu + H / 2.0));
            if (panel == 0) {
                g2.setColor(new java.awt.Color(0, 220, 230));
                int lx = (int) ((lagX - cx) / vu + W / 2.0), ly = (int) ((lagY - cy) / vu + H / 2.0), rr = (int) (r / vu);
                g2.drawOval(lx - rr, ly - rr, rr * 2, rr * 2);
                g2.drawLine(lx - 8, ly, lx + 8, ly); g2.drawLine(lx, ly - 8, lx, ly + 8);
            }
            g2.setColor(new java.awt.Color(255, 200, 0));
            int kx = (int) ((last[0] - cx) / vu + W / 2.0), ky = (int) ((last[1] - cy) / vu + H / 2.0);
            g2.fillOval(kx - 6, ky - 6, 12, 12);
            g2.setColor(java.awt.Color.BLACK);
            g2.drawOval(kx - 6, ky - 6, 12, 12);
            g2.dispose();
            out.getGraphics().drawImage(im, panel * (W + 8), 0, null);
        }
        ImageIO.write(out, "png", new File(a[6]));
        System.out.println("已写 " + a[6]);
    }

    static double pathLen(java.util.List<double[]> p) {
        double s = 0;
        for (int i = 1; i < p.size(); i++) s += Math.hypot(p.get(i)[0] - p.get(i - 1)[0], p.get(i)[1] - p.get(i - 1)[1]);
        return s;
    }

    /** calib <底图.png> <底图每像素多少世界单位> <小地图帧> <最小比例> <最大比例> <步长>：标定 mmScale 并打印全图定位结果 */
    static void calib(String[] a) throws Exception {
        Plane plane = loadPlane(a[1]);
        double upp = Double.parseDouble(a[2]);
        Frame f = load(a[3]);
        double lo = Double.parseDouble(a[4]), hi = Double.parseDouble(a[5]), st = Double.parseDouble(a[6]);
        MiniMapGeometry g = MiniMapGeometry.DEFAULT;
        long t0 = System.nanoTime();
        double s = Locator.calibrateScale(f, g, plane, lo, hi, st);
        System.out.printf("标定：1u = %.3f 个底图像素 = %.3f 世界单位（%d ms）%n", s, s * upp, (System.nanoTime() - t0) / 1000000);
    }

    /**
     * real <底图.png> <底图每像素世界单位> <mmScale> <帧目录> <每帧间隔秒> [首帧序号 末帧序号 [acceptLocal psrLocal lostAfter]]
     * 用真实底图逐帧定位，打印状态、得分、领先幅度、旁瓣比、世界坐标和相邻帧速度（世界单位/秒）。
     * 世界坐标：x = 星图的 lng，y = -lat（向南为正，左上角是 (-8192, -8192)），和屏幕坐标同向。
     */
    static void real(String[] a) throws Exception {
        Plane plane = loadPlane(a[1]);
        double upp = Double.parseDouble(a[2]);
        double ms = Double.parseDouble(a[3]);
        File[] fs = new File(a[4]).listFiles((d, n) -> n.endsWith(".jpg"));
        Arrays.sort(fs);
        double dt = Double.parseDouble(a[5]);
        int from = a.length > 6 ? Integer.parseInt(a[6]) : 1, to = a.length > 7 ? Integer.parseInt(a[7]) : fs.length;
        MiniMapGeometry g = MiniMapGeometry.DEFAULT;
        BaseMap map = new BaseMap("real", plane, ms, -8192, -8192, upp);
        Locator loc = new Locator(map, g);
        // 可选：放宽局部跟踪的门槛看看「路径是否连得上」（诊断用，不是产品参数）：acceptLocal psrLocal lostAfter
        if (a.length > 8) loc.params.acceptLocal = Double.parseDouble(a[8]);
        if (a.length > 9) loc.params.psrLocal = Double.parseDouble(a[9]);
        if (a.length > 10) loc.params.lostAfter = Integer.parseInt(a[10]);
        long t = 0;
        double px = Double.NaN, py = Double.NaN;
        int ok = 0, n = 0;
        for (int i = from - 1; i < Math.min(to, fs.length); i++) {
            Frame fr = load(fs[i].getPath());
            Fix fx = loc.update(fr, t);
            t += (long) (dt * 1000);
            n++;
            if (fx.state == Fix.State.TRACKING) {
                ok++;
                double sp = Double.isNaN(px) ? Double.NaN : Math.hypot(fx.x - px, fx.y - py) * upp / dt;
                System.out.printf("  %s  %s 世界(x %.1f, y %.1f)  得分 %.3f/%.3f 领先 %.2f  置信 %.2f  速度 %.1f 世界单位/秒 (%.2f u/s)  %d ms%s%n",
                        fs[i].getName(), fx.global ? "全图" : "局部", fx.worldX, fx.worldY, fx.score, fx.scoreTrim, fx.margin, fx.conf,
                        sp, sp / (ms * upp), fx.costMs, fx.stale ? " [旧]" : "");
                px = fx.x; py = fx.y;
            } else {
                System.out.printf("  %s  %s  %s%n", fs[i].getName(), fx.state, fx.note);
                if (fx.state == Fix.State.LOST) { px = Double.NaN; py = Double.NaN; }
            }
        }
        System.out.printf("== %s：%d 帧，定位成功 %d 帧%n", a[4], n, ok);
    }

    // ---- proxy ----
    static void proxy(String[] a) throws Exception {
        Frame big = load(a[1]);
        Plane plane = Plane.fromArgb(big.px, big.w, big.h);
        MiniMapGeometry g = MiniMapGeometry.DEFAULT;
        Frame first = load(a[2]);
        long t0 = System.nanoTime();
        double s = Locator.calibrateScale(first, g, plane, 1.0, 3.2, 0.05);
        System.out.printf("标定比例：1u = %.2f 个底图像素（%d ms）%n", s, (System.nanoTime() - t0) / 1000000);
        BaseMap map = new BaseMap("proxy", plane, s, 0, 0, 1);
        for (int i = 2; i < a.length; i++) {
            Locator loc = new Locator(map, g);
            Frame f = load(a[i]);
            Fix fx = loc.update(f, 1000);
            System.out.println(new File(a[i]).getName() + " → " + fx);
            Fix again = loc.update(f, 1250);   // 同一帧再来一次：走局部跟踪
            System.out.println("   再来一帧（局部）→ " + again);
        }
    }

    // ---- odo ----
    static void odo(String dir, double dt) throws Exception {
        File[] fs = new File(dir).listFiles((d, n) -> n.endsWith(".jpg"));
        Arrays.sort(fs);
        MiniMapGeometry g = MiniMapGeometry.DEFAULT;
        // 模板半径比圆盘小一圈，留出位移空间：圆盘 58u，模板 40u → 最大可测位移 ±18u
        MiniMapGeometry gt = new MiniMapGeometry(g.cx, g.cy, 40, g.arrowR, g.ringR);
        int win = (int) (g.matchR - gt.matchR);
        Frame prev = null;
        Template.Source ps = null;
        Plane pp = null;
        int n = 0, ok = 0, edge = 0, fbBad = 0;
        double sumSpeed = 0, maxSpeed = 0;
        StringBuilder sb = new StringBuilder();
        java.util.List<Double> scores = new java.util.ArrayList<Double>();
        java.util.List<Double> psrs = new java.util.ArrayList<Double>();
        for (File f : fs) {
            Frame cur = load(f.getPath());
            Template.Source cs = new Template.Source(cur, MiniMapGeometry.HP_U);
            Plane cp = Plane.fromArgb(cur.px, cur.w, cur.h).highPass((int) Math.round(MiniMapGeometry.HP_U));
            if (prev != null) {
                n++;
                Template t = Template.build(cs, gt, 1.0);
                Zncc.Peak p = t == null ? null : Zncc.search(pp, t, (int) g.cx - win, (int) g.cy - win, (int) g.cx + win, (int) g.cy + win, 3);
                if (p != null) {
                    double dx = p.sx - g.cx, dy = p.sy - g.cy;
                    // 反向：用上一帧的模板在这一帧里找
                    Template t2 = Template.build(ps, gt, 1.0);
                    Zncc.Peak q = t2 == null ? null : Zncc.search(cp, t2, (int) g.cx - win, (int) g.cy - win, (int) g.cx + win, (int) g.cy + win, 3);
                    double fb = q == null ? Double.NaN : Math.hypot(dx + (q.sx - g.cx), dy + (q.sy - g.cy));
                    boolean onEdge = Math.abs(p.x - g.cx) >= win - 1 || Math.abs(p.y - g.cy) >= win - 1;
                    double sp = Math.hypot(dx, dy) / dt;
                    if (p.score >= 0.5) { ok++; sumSpeed += sp; maxSpeed = Math.max(maxSpeed, sp); }
                    if (onEdge) edge++;
                    if (!Double.isNaN(fb) && fb > 1.5) fbBad++;
                    scores.add(p.score); psrs.add(p.psr);
                    sb.append(String.format("  %s  位移(%.1f,%.1f)u 速度 %.1fu/s 得分 %.3f 反向差 %.2f%s%n", f.getName(), dx, dy, sp, p.score, fb, onEdge ? " [贴窗口边]" : ""));
                } else {
                    sb.append("  ").append(f.getName()).append("  无结果\n");
                }
            }
            prev = cur; ps = cs; pp = cp;
        }
        double[] sc = new double[scores.size()];
        for (int i = 0; i < sc.length; i++) sc[i] = scores.get(i);
        Arrays.sort(sc);
        double[] pv = new double[psrs.size()];
        for (int i = 0; i < pv.length; i++) pv[i] = psrs.get(i);
        Arrays.sort(pv);
        System.out.print(sb);
        System.out.printf("   峰旁瓣比：最小 %.1f，p10 %.1f，中位 %.1f（阈值：局部 6.5）%n", pv.length == 0 ? 0 : pv[0], pv.length == 0 ? 0 : pv[(int) (pv.length * 0.1)], pv.length == 0 ? 0 : pv[pv.length / 2]);
        System.out.printf("== %s：%d 对相邻帧，得分≥0.5 的 %d 对；平均速度 %.2fu/s，最大 %.2fu/s；贴窗口边 %d 对；正反向不一致(>1.5u) %d 对；得分 p10=%.3f 中位=%.3f%n",
                dir, n, ok, ok == 0 ? 0 : sumSpeed / ok, maxSpeed, edge, fbBad,
                sc.length == 0 ? Double.NaN : sc[(int) (sc.length * 0.1)], sc.length == 0 ? Double.NaN : sc[sc.length / 2]);
    }
}
