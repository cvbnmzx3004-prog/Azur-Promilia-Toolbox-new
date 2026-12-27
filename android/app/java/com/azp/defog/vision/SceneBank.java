package com.azp.defog.vision;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 界面库：每个界面（委托主界面、编队界面、结算界面…）若干张样本，学出「这个界面固定不变的地方」，再拿来认当前画面。
 *
 * 怎么学：
 *   · 同一个界面的几张样本里，每一格的颜色都差不多 → 这一格是「固定元素」（左上角标题、按钮、弹窗框、角色立绘）；
 *     颜色每张都不一样的格子（任务列表、队伍头像、背景动画）不用；
 *   · 再和「别的界面」的样本比：别的界面里也是这个颜色的格子没有区分力，不用；
 *   · 把屏幕分成 6×3 块，每块最多取 24 格，保证固定元素分布在整个屏幕上，而不是挤在某一个角落
 *     （编队界面换了队伍，中间的头像变了，其余的标题 / 按钮 / 背景框架照样能对上）。
 * 怎么认：当前画面里，有多大比例的固定元素格子颜色还对得上。比例 ≥ 该界面自己的门槛就认作它。
 *   门槛 = 样本里「最像它的别的界面」的得分 + 0.20，限制在 0.60 ~ 0.88。
 *
 * 样本分两类：
 *   · 内置（builtin）：随工具发的，来自开发时的示例截图；
 *   · 我录的（mine）：用户在手机上录的。某个界面只要录了自己的，就只用自己的（内置的只对同样排版的屏幕有效）。
 *   「其他界面」（negative=true）不是要认的界面，只是反例：把容易认错的画面录进去，可以压住误判。
 *
 * 线程：取帧线程 match()，界面线程 record()/clear()，所有对外方法都是 synchronized。纯 Java，没有 android 依赖。
 */
public final class SceneBank {

    public static final String OTHER = "other";
    public static final int MAX_MINE = 8;

    // 学习参数（用 18 张真实截图做过留一法验证，见 tools/scene-regress）
    static final int BLOCK_W = 8, BLOCK_H = 9;          // 48×27 的格子分成 6×3 块
    static final int PER_BLOCK = 24;
    static final int MIN_ANCHORS = 40;
    static final int STABLE_DEV = 14;
    static final double AGREE_MAX = 0.25;
    static final double TH_MIN = 0.60, TH_MAX = 0.88, TH_MARGIN = 0.20;

    /** 一张样本 */
    public static final class Sample {
        public final byte[] cells;
        public final int aspect;        // 宽高比 × 1000
        public final long time;         // 录制时刻（秒）
        public Sample(byte[] cells, int aspect, long time) {
            this.cells = cells; this.aspect = aspect; this.time = time;
        }
    }

    /** 一个界面 */
    public static final class Scene {
        public final String id, name;
        public final boolean negative;
        final List<Sample> builtin = new ArrayList<Sample>();
        final List<Sample> mine = new ArrayList<Sample>();
        Scene(String id, String name, boolean negative) {
            this.id = id; this.name = name; this.negative = negative;
        }
    }

    /** 学到的某个界面在某种屏幕比例下的固定元素 */
    static final class Model {
        final String id;
        final int[] cell;           // 固定元素是哪些格
        final byte[] mean;          // 它们应有的颜色（r,g,b）
        final int[] tol;            // 每格容差
        final double threshold;
        final int samples;
        Model(String id, int[] cell, byte[] mean, int[] tol, double threshold, int samples) {
            this.id = id; this.cell = cell; this.mean = mean; this.tol = tol;
            this.threshold = threshold; this.samples = samples;
        }
        /**
         * 带屏蔽表的得分：被盖住的格子不参与，只看剩下的。盖掉的固定点太多（超过 30%）时不下结论，返回 0
         * ——宁可认不出，也不要在只剩零星几个点的情况下乱认。
         */
        double score(byte[] cells, boolean[] mask) {
            if (mask == null) return score(cells);
            int ok = 0, used = 0;
            for (int a = 0; a < cell.length; a++) {
                if (mask[cell[a]]) continue;
                used++;
                int k = cell[a] * 3;
                int d0 = Math.abs((cells[k] & 0xFF) - (mean[a * 3] & 0xFF));
                int d1 = Math.abs((cells[k + 1] & 0xFF) - (mean[a * 3 + 1] & 0xFF));
                int d2 = Math.abs((cells[k + 2] & 0xFF) - (mean[a * 3 + 2] & 0xFF));
                if (Math.max(d0, Math.max(d1, d2)) <= tol[a]) ok++;
            }
            if (used < cell.length * 0.7) return 0;
            return ok / (double) used;
        }

        double score(byte[] cells) {
            int ok = 0;
            for (int a = 0; a < cell.length; a++) {
                int k = cell[a] * 3;
                int d0 = Math.abs((cells[k] & 0xFF) - (mean[a * 3] & 0xFF));
                int d1 = Math.abs((cells[k + 1] & 0xFF) - (mean[a * 3 + 1] & 0xFF));
                int d2 = Math.abs((cells[k + 2] & 0xFF) - (mean[a * 3 + 2] & 0xFF));
                if (Math.max(d0, Math.max(d1, d2)) <= tol[a]) ok++;
            }
            return cell.length == 0 ? 0 : ok / (double) cell.length;
        }
    }

    /** 一次认界面的结果 */
    public static final class Match {
        public final String id, name;
        public final double score, threshold;
        Match(String id, String name, double score, double threshold) {
            this.id = id; this.name = name; this.score = score; this.threshold = threshold;
        }
    }

    private final LinkedHashMap<String, Scene> scenes = new LinkedHashMap<String, Scene>();
    private final Map<Integer, Map<String, Model>> cache = new HashMap<Integer, Map<String, Model>>();

    /** 最近一次 match 的各界面得分，写进取帧记录便于调门槛 */
    private String lastScores = "";

    public synchronized void declare(String id, String name, boolean negative) {
        if (!scenes.containsKey(id)) scenes.put(id, new Scene(id, name, negative));
    }

    private Scene scene(String id) {
        Scene s = scenes.get(id);
        return s;
    }

    public synchronized List<Scene> list() {
        return new ArrayList<Scene>(scenes.values());
    }

    public synchronized String nameOf(String id) {
        Scene s = scene(id);
        return s == null ? id : s.name;
    }

    public synchronized void addBuiltin(String id, Sample sm) {
        Scene s = scene(id);
        if (s == null) return;
        s.builtin.add(sm);
        cache.clear();
    }

    /** 加一张「我录的」；超过 MAX_MINE 张就丢最早的 */
    public synchronized void addMine(String id, Sample sm) {
        Scene s = scene(id);
        if (s == null) return;
        s.mine.add(sm);
        while (s.mine.size() > MAX_MINE) s.mine.remove(0);
        cache.clear();
    }

    /** 从缩略图录一张 */
    public synchronized void record(String id, Frame small, long timeSec) {
        addMine(id, new Sample(SceneGrid.cells(small), SceneGrid.aspect(small.srcW, small.srcH), timeSec));
    }

    public synchronized void clearMine(String id) {
        Scene s = scene(id);
        if (s != null) { s.mine.clear(); cache.clear(); }
    }

    public synchronized void clearAllMine() {
        for (Scene s : scenes.values()) s.mine.clear();
        cache.clear();
    }

    public synchronized int mineCount(String id) {
        Scene s = scene(id);
        return s == null ? 0 : s.mine.size();
    }

    public synchronized int builtinCount(String id) {
        Scene s = scene(id);
        return s == null ? 0 : s.builtin.size();
    }

    /** 这个界面实际用哪些样本：反例 = 内置 + 我录的；其余 = 有自己录的就只用自己的 */
    private static List<Sample> used(Scene s) {
        if (s.negative) {
            List<Sample> l = new ArrayList<Sample>(s.builtin);
            l.addAll(s.mine);
            return l;
        }
        return s.mine.isEmpty() ? s.builtin : s.mine;
    }

    private static List<byte[]> pick(List<Sample> in, int aspect) {
        List<byte[]> out = new ArrayList<byte[]>();
        for (Sample s : in) if (SceneGrid.sameAspect(s.aspect, aspect)) out.add(s.cells);
        return out;
    }

    private Map<String, Model> models(int aspect) {
        Map<String, Model> m = cache.get(aspect);
        if (m != null) return m;
        m = new LinkedHashMap<String, Model>();
        for (Scene s : scenes.values()) {
            if (s.negative) continue;
            List<byte[]> pos = pick(used(s), aspect);
            if (pos.isEmpty()) continue;
            List<byte[]> neg = new ArrayList<byte[]>();
            for (Scene o : scenes.values()) {
                if (o == s) continue;
                neg.addAll(pick(used(o), aspect));
            }
            Model md = learn(s.id, pos, neg);
            if (md != null) m.put(s.id, md);
        }
        cache.put(aspect, m);
        return m;
    }

    /** 这个屏幕比例下有没有可用的界面特征（没有就没法认，要先录） */
    public synchronized boolean hasModels(int aspect) {
        return !models(aspect).isEmpty();
    }

    /** 认当前画面；都不像返回 null */
    public synchronized Match match(byte[] cells, int aspect) {
        return match(cells, aspect, null);
    }

    /** 同上，mask 里为 true 的格子被别的东西盖住（比如工具自己的浮窗），不参与比较；null = 不屏蔽 */
    public synchronized Match match(byte[] cells, int aspect, boolean[] mask) {
        Map<String, Model> ms = models(aspect);
        Match best = null;
        double bestGap = -1;
        StringBuilder sb = new StringBuilder();
        for (Model md : ms.values()) {
            double sc = md.score(cells, mask);
            if (sb.length() > 0) sb.append(" ");
            sb.append(md.id).append("=").append(String.format("%.2f", sc)).append("/").append(String.format("%.2f", md.threshold));
            double gap = sc - md.threshold;
            if (gap >= 0 && gap > bestGap) {
                bestGap = gap;
                best = new Match(md.id, nameOf(md.id), sc, md.threshold);
            }
        }
        lastScores = sb.toString();
        return best;
    }

    public synchronized String lastScores() {
        return lastScores;
    }

    /** 一句话说明每个界面的样本数和是否可用 */
    public synchronized String summary(int aspect) {
        StringBuilder sb = new StringBuilder();
        Map<String, Model> ms = aspect > 0 ? models(aspect) : new HashMap<String, Model>();
        for (Scene s : scenes.values()) {
            if (sb.length() > 0) sb.append("；");
            sb.append(s.name).append("：");
            if (s.negative) {
                sb.append(s.builtin.size() + s.mine.size()).append(" 张反例");
            } else {
                sb.append(s.mine.isEmpty() ? "内置 " + s.builtin.size() : "我录的 " + s.mine.size()).append(" 张");
                if (aspect > 0) {
                    Model md = ms.get(s.id);
                    sb.append(md == null ? "（当前屏幕比例不可用）" : "（" + md.cell.length + " 个固定点）");
                }
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ 学习

    static Model learn(String id, List<byte[]> pos, List<byte[]> neg) {
        int n = pos.size();
        int N = SceneGrid.N;
        double[] mean = new double[N * 3];
        int[] dev = new int[N];
        for (int c = 0; c < N; c++) {
            for (int ch = 0; ch < 3; ch++) {
                double sum = 0;
                for (byte[] p : pos) sum += p[c * 3 + ch] & 0xFF;
                mean[c * 3 + ch] = sum / n;
            }
            int d = 0;
            for (byte[] p : pos) {
                for (int ch = 0; ch < 3; ch++) {
                    d = Math.max(d, (int) Math.round(Math.abs((p[c * 3 + ch] & 0xFF) - mean[c * 3 + ch])));
                }
            }
            dev[c] = d;
        }
        // 每格的容差：只有一张样本时不知道哪里会动，给一个统一的宽容度
        int[] tol = new int[N];
        for (int c = 0; c < N; c++) {
            tol[c] = n >= 2 ? Math.max(14, Math.min(36, (int) Math.round(dev[c] * 1.5 + 12))) : 20;
        }
        // 每格「别的界面也是这个颜色」的比例
        double[] agree = new double[N];
        for (int c = 0; c < N; c++) {
            if (neg.isEmpty()) continue;
            int k = 0;
            for (byte[] o : neg) {
                int d = 0;
                for (int ch = 0; ch < 3; ch++) d = Math.max(d, (int) Math.round(Math.abs((o[c * 3 + ch] & 0xFF) - mean[c * 3 + ch])));
                if (d <= tol[c]) k++;
            }
            agree[c] = k / (double) neg.size();
        }
        // 每块里挑固定、且最有区分力的格
        List<Integer> chosen = new ArrayList<Integer>();
        int bx = SceneGrid.GW / BLOCK_W, by = SceneGrid.GH / BLOCK_H;
        for (int bj = 0; bj < by; bj++) {
            for (int bi = 0; bi < bx; bi++) {
                List<Integer> cand = new ArrayList<Integer>();
                for (int j = bj * BLOCK_H; j < (bj + 1) * BLOCK_H; j++) {
                    for (int i = bi * BLOCK_W; i < (bi + 1) * BLOCK_W; i++) {
                        int c = j * SceneGrid.GW + i;
                        boolean stable = n < 2 || dev[c] <= STABLE_DEV;
                        if (stable && agree[c] <= AGREE_MAX) cand.add(c);
                    }
                }
                final double[] ag = agree;
                final int[] dv = dev;
                java.util.Collections.sort(cand, new java.util.Comparator<Integer>() {
                    @Override public int compare(Integer a, Integer b) {
                        double ka = ag[a] * 100 + dv[a], kb = ag[b] * 100 + dv[b];
                        return ka < kb ? -1 : ka > kb ? 1 : a - b;
                    }
                });
                for (int q = 0; q < Math.min(PER_BLOCK, cand.size()); q++) chosen.add(cand.get(q));
            }
        }
        if (chosen.size() < MIN_ANCHORS) return null;

        int[] cell = new int[chosen.size()];
        byte[] mn = new byte[cell.length * 3];
        int[] tl = new int[cell.length];
        for (int a = 0; a < cell.length; a++) {
            int c = chosen.get(a);
            cell[a] = c;
            for (int ch = 0; ch < 3; ch++) mn[a * 3 + ch] = (byte) Math.round(mean[c * 3 + ch]);
            tl[a] = tol[c];
        }
        Model tmp = new Model(id, cell, mn, tl, 1.0, n);
        double maxNeg = 0;
        for (byte[] o : neg) maxNeg = Math.max(maxNeg, tmp.score(o));
        double th = Math.max(TH_MIN, Math.min(TH_MAX, maxNeg + TH_MARGIN));
        return new Model(id, cell, mn, tl, th, n);
    }

    // ------------------------------------------------------------ 存取（纯文本）

    private static final String HEAD = "AZPSCENES 1";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    static String hex(byte[] b) {
        char[] c = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            c[i * 2] = HEX[(b[i] >> 4) & 0xF];
            c[i * 2 + 1] = HEX[b[i] & 0xF];
        }
        return new String(c);
    }

    static byte[] unhex(String s) {
        if (s.length() != SceneGrid.N * 6) return null;
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16), lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            b[i] = (byte) (hi << 4 | lo);
        }
        return b;
    }

    /** 导出：mine=true 只导出我录的；否则只导出内置的（生成默认文件用） */
    public synchronized String serialize(boolean mineOnly) {
        StringBuilder sb = new StringBuilder(HEAD).append('\n');
        for (Scene s : scenes.values()) {
            List<Sample> l = mineOnly ? s.mine : s.builtin;
            if (l.isEmpty()) continue;
            sb.append("scene ").append(s.id).append(' ').append(s.negative ? '-' : '+').append(' ').append(s.name).append('\n');
            for (Sample sm : l) {
                sb.append("s ").append(sm.aspect).append(' ').append(sm.time).append(' ').append(hex(sm.cells)).append('\n');
            }
        }
        return sb.toString();
    }

    /** 导入：builtin=true 放进内置样本，否则放进「我录的」。认不出的行跳过，不会抛异常。返回导入的样本数 */
    public synchronized int load(String text, boolean builtin) {
        if (text == null) return 0;
        int count = 0;
        String cur = null;
        for (String line : text.split("\n")) {
            line = line.trim();
            if (line.startsWith("scene ")) {
                String[] p = line.split(" ", 4);
                if (p.length < 4) { cur = null; continue; }
                declare(p[1], p[3], "-".equals(p[2]));
                cur = p[1];
            } else if (line.startsWith("s ") && cur != null) {
                String[] p = line.split(" ");
                if (p.length < 4) continue;
                try {
                    byte[] cells = unhex(p[3]);
                    if (cells == null) continue;
                    Sample sm = new Sample(cells, Integer.parseInt(p[1]), Long.parseLong(p[2]));
                    Scene s = scene(cur);
                    if (s == null) continue;
                    if (builtin) s.builtin.add(sm); else { s.mine.add(sm); while (s.mine.size() > MAX_MINE) s.mine.remove(0); }
                    count++;
                } catch (NumberFormatException ignored) { }
            }
        }
        cache.clear();
        return count;
    }
}
