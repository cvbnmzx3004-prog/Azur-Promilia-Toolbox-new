import com.azp.defog.vision.Frame;
import com.azp.defog.vision.RawScreencap;
import com.azp.defog.vision.Roi;
import com.azp.defog.vision.SceneBank;
import com.azp.defog.vision.SceneGrid;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 界面识别的离线回归：用一批真实截图验证「认得对不对」。
 *
 *   sh tools/scene-regress/run.sh <截图目录> [--gen app/assets/scenes/default.txt]
 *
 * 截图目录里放 labels.txt（制表符分隔：文件名 ⇥ 界面 id），界面 id：entry / form / result / battle / other。
 * other = 不属于前几类的画面（反例）。做三件事：
 *   1. 全部样本训练、再认一遍（训练集准确率）；
 *   2. 留一法：每次拿掉一张当没见过的画面去认（真正的泛化能力）；
 *   3. 抗扰动：给特征加噪声、换内容，看会不会认丢；
 * --gen 把全部样本写成内置默认文件（assets/scenes/default.txt）。
 */
public class SceneRegress {

    static final String[][] SCENES = {
            {"entry", "委托主界面", "+"}, {"form", "编队界面", "+"},
            {"result", "结算界面", "+"}, {"battle", "战斗界面", "+"},
            {"other", "其他界面", "-"}};

    static class Img { String file, label; byte[] cells; int aspect; int w, h; int[] px; }

    static SceneBank newBank() {
        SceneBank b = new SceneBank();
        for (String[] s : SCENES) b.declare(s[0], s[1], "-".equals(s[2]));
        return b;
    }

    static List<Img> load(File dir) throws Exception {
        List<Img> out = new ArrayList<Img>();
        for (String line : Files.readAllLines(new File(dir, "labels.txt").toPath(), StandardCharsets.UTF_8)) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split("\t");
            if (p.length < 2) continue;
            File f = new File(dir, p[0]);
            if (!f.isFile()) { System.out.println("  （缺文件，跳过）" + p[0]); continue; }
            BufferedImage bi = ImageIO.read(f);
            int w = bi.getWidth(), h = bi.getHeight();
            int[] px = new int[w * h];
            bi.getRGB(0, 0, w, h, px, 0, w);
            int step = Frame.stepFor(w, SceneGrid.SAMPLE_W);
            Frame small = Frame.sampleWhole(px, w, h, step);
            Img im = new Img();
            im.file = p[0]; im.label = p[1].trim(); im.w = w; im.h = h; im.px = px;
            im.cells = SceneGrid.cells(small);
            im.aspect = SceneGrid.aspect(w, h);
            out.add(im);
        }
        return out;
    }

    static SceneBank build(List<Img> imgs, int skip) {
        SceneBank b = newBank();
        for (int i = 0; i < imgs.size(); i++) {
            if (i == skip) continue;
            Img im = imgs.get(i);
            b.addBuiltin(im.label, new SceneBank.Sample(im.cells, im.aspect, 0));
        }
        return b;
    }

    static String verdict(SceneBank b, byte[] cells, int aspect) {
        SceneBank.Match m = b.match(cells, aspect);
        return m == null ? "none" : m.id;
    }

    static void put32(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }

    static String expect(String label) { return "other".equals(label) ? "none" : label; }

    public static void main(String[] a) throws Exception {
        File dir = new File(a[0]);
        List<Img> imgs = load(dir);
        System.out.println("载入 " + imgs.size() + " 张");
        int pass = 0, total = 0;

        // 1) 训练集
        SceneBank all = build(imgs, -1);
        System.out.println("\n[1] 全部样本训练后再认（训练集）");
        System.out.println("    " + all.summary(imgs.get(0).aspect));
        for (Img im : imgs) {
            String v = verdict(all, im.cells, im.aspect);
            boolean ok = v.equals(expect(im.label));
            total++; if (ok) pass++;
            System.out.printf("  %s %-28s 期望 %-6s 认成 %-6s  %s%n", ok ? "✓" : "✗", im.file, expect(im.label), v, all.lastScores());
        }
        System.out.println("  训练集 " + pass + "/" + total);

        // 2) 留一法
        int p2 = 0, t2 = 0;
        System.out.println("\n[2] 留一法：拿掉这一张再训练，用它当没见过的画面去认");
        for (int i = 0; i < imgs.size(); i++) {
            Img im = imgs.get(i);
            SceneBank b = build(imgs, i);
            String v = verdict(b, im.cells, im.aspect);
            boolean ok = v.equals(expect(im.label));
            t2++; if (ok) p2++;
            System.out.printf("  %s %-28s 期望 %-6s 认成 %-6s  %s%n", ok ? "✓" : "✗", im.file, expect(im.label), v, b.lastScores());
        }
        System.out.println("  留一法 " + p2 + "/" + t2);

        // 3) 抗扰动：全部样本训练，给每张特征加随机噪声（±amp），应该仍认成原来的
        System.out.println("\n[3] 抗扰动：特征加噪声 / 局部换成别的画面（用全部样本训练）");
        Random rnd = new Random(7);
        for (int amp : new int[]{6, 12}) {
            int ok = 0, tt = 0;
            for (Img im : imgs) {
                for (int rep = 0; rep < 5; rep++) {
                    byte[] c = im.cells.clone();
                    for (int k = 0; k < c.length; k++) {
                        int v = (c[k] & 0xFF) + rnd.nextInt(amp * 2 + 1) - amp;
                        c[k] = (byte) Math.max(0, Math.min(255, v));
                    }
                    tt++;
                    if (verdict(all, c, im.aspect).equals(expect(im.label))) ok++;
                }
            }
            System.out.println("  噪声 ±" + amp + "：" + ok + "/" + tt);
        }
        // 局部换内容：把某一块（队伍头像 / 任务列表 / 关卡说明所在位置）换成别的画面的同位置，模拟「换了队伍」「换了关卡」
        int[][] regions = {{24, 2, 44, 23}, {0, 2, 23, 24}};
        String[] rname = {"右侧中部（队伍头像 / 任务列表）", "左半（关卡说明 / 背景）"};
        for (int r = 0; r < regions.length; r++) {
            int ok = 0, tt = 0;
            StringBuilder bad = new StringBuilder();
            double minScoreRatio = 9;
            for (Img im : imgs) {
                if (im.label.equals("other")) continue;
                // 左半是委托主界面的角色立绘、结算弹窗的白卡片，换掉它们等于换了界面；只有编队界面的左半（关卡说明 + 背景）会随关卡变
                if (r == 1 && !im.label.equals("form")) continue;
                for (Img donor : imgs) {
                    if (donor == im) continue;
                    byte[] c = im.cells.clone();
                    for (int j = regions[r][1]; j < regions[r][3]; j++) for (int i = regions[r][0]; i < regions[r][2]; i++) {
                        int k = (j * SceneGrid.GW + i) * 3;
                        System.arraycopy(donor.cells, k, c, k, 3);
                    }
                    tt++;
                    String v = verdict(all, c, im.aspect);
                    if (v.equals(im.label)) ok++;
                    else if (bad.length() < 400) bad.append("\n      ✗ ").append(im.file).append(" ← ").append(donor.file).append(" 认成 ").append(v);
                }
            }
            System.out.println("  把" + rname[r] + "换成别的画面：" + ok + "/" + tt + bad);
        }

        // 4) 从「原始截图字节」走完整条链：和手机上 Shizuku 默认路线一样（screencap 原始输出 → 解析 → 缩略图 → 特征 → 认界面）
        System.out.println("\n[4] 原始截图路线（合成 screencap 原始输出，12 字节头 + RGBA）");
        int rawOk = 0, rawSame = 0;
        Roi strip = Roi.topRight(0.30f, 0.15f);
        for (Img im : imgs) {
            byte[] raw = new byte[12 + im.w * im.h * 4];
            put32(raw, 0, im.w); put32(raw, 4, im.h); put32(raw, 8, 1);
            for (int i = 0; i < im.px.length; i++) {
                int c = im.px[i], o = 12 + i * 4;
                raw[o] = (byte) (c >> 16); raw[o + 1] = (byte) (c >> 8); raw[o + 2] = (byte) c; raw[o + 3] = (byte) 0xFF;
            }
            RawScreencap.Parsed pr = RawScreencap.parse(raw, raw.length, new Roi[]{strip}, SceneGrid.SAMPLE_W);
            if (pr.frame == null || pr.frame.small == null) { System.out.println("  ✗ 解析失败：" + im.file + " " + pr.error); continue; }
            byte[] cells = SceneGrid.cells(pr.frame.small);
            if (java.util.Arrays.equals(cells, im.cells)) rawSame++;
            if (verdict(all, cells, SceneGrid.aspect(pr.frame.srcW, pr.frame.srcH)).equals(expect(im.label))) rawOk++;
        }
        System.out.println("  特征与「直接从图片抽样」逐格相同：" + rawSame + "/" + imgs.size() + "；认对：" + rawOk + "/" + imgs.size());
        {
            Img t = imgs.get(0);
            byte[] raw = new byte[12 + t.w * t.h * 4];
            put32(raw, 0, t.w); put32(raw, 4, t.h); put32(raw, 8, 1);
            for (int k = 0; k < 20; k++) RawScreencap.parse(raw, raw.length, new Roi[]{strip}, SceneGrid.SAMPLE_W);
            int n2 = 100;
            long a0 = System.nanoTime();
            for (int k = 0; k < n2; k++) RawScreencap.parse(raw, raw.length, new Roi[]{strip}, 0);
            double onlyStrip = (System.nanoTime() - a0) / 1e6 / n2;
            a0 = System.nanoTime();
            for (int k = 0; k < n2; k++) RawScreencap.parse(raw, raw.length, new Roi[]{strip}, SceneGrid.SAMPLE_W);
            double both = (System.nanoTime() - a0) / 1e6 / n2;
            a0 = System.nanoTime();
            for (int k = 0; k < n2; k++) RawScreencap.parse(raw, raw.length, new Roi[0], 0);
            double whole = (System.nanoTime() - a0) / 1e6 / n2;
            System.out.printf("  解析耗时（%d×%d，电脑上）：只要条带 %.2f ms；条带 + 缩略图 %.2f ms；若转整屏 %.2f ms%n", t.w, t.h, onlyStrip, both, whole);
        }

        // 5) 耗时
        System.out.println("\n[5] 耗时（缩略图 → 特征 → 认界面）");
        Img t = imgs.get(0);
        int step = Frame.stepFor(t.w, SceneGrid.SAMPLE_W);
        int sw = Frame.smallW(t.w, step), sh = Frame.smallW(t.h, step);
        int[] px = new int[sw * sh];
        Frame small = new Frame(px, sw, sh, t.w, t.h, 0, 0);
        for (int k = 0; k < 200; k++) SceneGrid.cells(small);
        long t0 = System.nanoTime();
        int n = 2000;
        for (int k = 0; k < n; k++) all.match(SceneGrid.cells(small), t.aspect);
        System.out.printf("  缩略图 %d×%d：每次 %.3f ms%n", sw, sh, (System.nanoTime() - t0) / 1e6 / n);

        if (a.length >= 3 && "--gen".equals(a[1])) {
            File out = new File(a[2]);
            if (out.getParentFile() != null) out.getParentFile().mkdirs();
            Files.write(out.toPath(), all.serialize(false).getBytes(StandardCharsets.UTF_8));
            System.out.println("\n已写入 " + out + "（" + out.length() / 1024 + " KB）");
        }
    }
}
