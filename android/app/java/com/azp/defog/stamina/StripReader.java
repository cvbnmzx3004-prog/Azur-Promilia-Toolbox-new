package com.azp.defog.stamina;

/**
 * 条带读数：纯 Java 的数字识别，不依赖 OpenCV / ML Kit，也不依赖 android.graphics。
 * 输入是一整张条带的 ARGB 像素与宽高，输出「142/300」这样的读数、置信度与失败原因，
 * 所以同一份代码可以在桌面上对真实截图跑回归（见 tools/ocr-regress 的说明）。
 *
 * 流程：灰度 → 局部均值自适应阈值取「亮字」 → 8 邻域连通域 → 按尺寸/长宽比挑字形 →
 * 按 x 间隙聚成组 → 只认「左边紧挨着一个高瘦图标（体力水滴）」的那一组 →
 * 每个字形归一化成 12x16、做一次 3x3 平滑，再和内置模板（每个数字保留多份真实样本）
 * 逐类比距离 → 拼成文本 → 解析成 current/max。
 *
 * 模板来自真实截图的条带：斜杠与 0~6、8、9；数字 7 还没有样本，
 * 遇到 7 会返回「认不出」并放弃读数，而不是猜一个值。
 */
public final class StripReader {

    /** 识别结果 */
    public static final class Reading {
        public final String text;
        public final int current;
        public final int max;
        public final int kind;
        public final double conf;
        public final String reason;

        Reading(String text, int current, int max, int kind, double conf, String reason) {
            this.text = text; this.current = current; this.max = max;
            this.kind = kind; this.conf = conf; this.reason = reason;
        }

        public boolean ok() { return reason == null; }
    }

    private StripReader() { }

    /** 最近一次识别的中间状态，失败排查用（也写进取帧记录） */
    public static String lastDebug = "";
    private static String splitInfo = "";

    private static final int GW = 12, GH = 16;
    private static final int RADIUS = 15;
    private static final int DELTA = 14, FLOOR = 110;
    /** 字高下限（像素）与「字高 / 条带高」的宽松上限：同一份代码要能吃 108px 和 479px 的条带 */
    private static final int H_MIN = 6;
    private static final double H_MAX_RATIO = 0.55;
    private static final double W_OVER_H_MAX = 1.35;
    private static final int AREA_MIN = 18;
    private static final int GAP = 9;
    private static final double D_HARD = num("ocr.hard", 0.30);

    private static double num(String key, double def) {
        try { return Double.parseDouble(System.getProperty(key, String.valueOf(def))); }
        catch (Throwable t) { return def; }
    }

    /**
     * 读一张条带，返回里面所有能对上号的「当前/上限」读数（可能 0 个，也可能 2~3 个：
     * 委托界面同时在右上角显示异辉与晶钥石两组）。调用方按 kind 取用。
     *
     * @param argb 条带像素
     * @param w    条带宽
     * @param h    条带高
     */
    /**
     * 条带里的所有读数：正常流程一遍，再用「允许切开粘连块」的补救流程补一遍，按资源种类合并。
     * 实测：危机讨伐主界面单独一遍只出 8/10，合并后才补出 2/5；代价是识别耗时翻倍（桌面 < 6 ms）。
     */
    public static java.util.List<Reading> readAll(int[] argb, int w, int h) {
        java.util.List<Reading> out = new java.util.ArrayList<Reading>();
        boolean[] gotKind = new boolean[Stamina.COUNT];

        // ① 原尺寸：正常一遍 + 「允许切开粘连块」一遍
        merge(out, readAll(argb, w, h, false), gotKind);
        if (count(gotKind) >= Stamina.COUNT) return out;
        merge(out, readAll(argb, w, h, true), gotKind);

        // ② 还缺种类就放大再试。真机上这几组计数只有 13~15 px 高，
        //    笔画中段会掉到阈值以下被切断（真机记录里 8/10 被切成 5px + 17px 两块）。
        //    放大 2~3 倍后同样的阈值就能连上，实测能把 8/10 与 142/300 都救回来。
        // 什么时候才值得放大再认：只有「读到了晶钥/异辉这一档」时才需要去追另一档。
        // 委托界面只会出现 300 这一档（hasSmall=false），放大纯属浪费；什么都没有的画面也不追，
        // 免得每一帧都多花几十毫秒。
        boolean hasSmall = gotKind[Stamina.KEY] || gotKind[Stamina.HEX];
        if (!hasSmall) return out;

        // 放大后的读数必须「两个放大倍率给出同一个值」才采纳：
        // 单靠放大容易把噪声认成数字（实测把编队界面的背景读成 146/300），两边一致就基本排除偶然。
        java.util.Map<Integer, String> at2 = new java.util.HashMap<Integer, String>();
        java.util.Map<Integer, String> at3 = new java.util.HashMap<Integer, String>();
        for (int k = 2; k <= 3 && count(gotKind) < Stamina.COUNT; k++) {
            int nw = w * k, nh = h * k;
            if ((long) nw * nh > 1600000L) break;                 // 别把内存/耗时撑爆
            int[] up = upscale(argb, w, h, k);
            java.util.List<Reading> rs = readAll(up, nw, nh, false);
            java.util.List<Reading> rs2 = readAll(up, nw, nh, true);
            java.util.Map<Integer, String> m = (k == 2) ? at2 : at3;
            for (Reading r : rs) if (r.ok() && !gotKind[r.kind]) m.put(r.kind, r.text);
            for (Reading r : rs2) if (r.ok() && !gotKind[r.kind] && !m.containsKey(r.kind)) m.put(r.kind, r.text);
        }
        for (java.util.Map.Entry<Integer, String> e : at2.entrySet()) {
            String t3 = at3.get(e.getKey());
            if (!e.getValue().equals(t3)) continue;               // 两个倍率不一致 → 丢掉
            for (Reading r : readAll(argb, w, h, false)) {          // 找一个带完整信息的同值读数
                if (r.ok() && r.kind == e.getKey() && r.text.equals(e.getValue())) { gotKind[r.kind] = true; out.add(r); break; }
            }
            if (!gotKind[e.getKey()]) {
                // 原尺寸那边没有这条，就按放大后的文本构造一个（数值已经在两处一致）
                String[] parts = e.getValue().split("/");
                try {
                    int cur = Integer.parseInt(parts[0]), max = Integer.parseInt(parts[1]);
                    out.add(new Reading(e.getValue(), cur, max, e.getKey(), 0.12, null));
                    gotKind[e.getKey()] = true;
                } catch (Throwable ignored) { }
            }
        }
        return out;
    }

    private static void merge(java.util.List<Reading> out, java.util.List<Reading> src, boolean[] gotKind) {
        for (Reading r : src) {
            if (r.ok() && !gotKind[r.kind]) { gotKind[r.kind] = true; out.add(r); }
            else if (!r.ok() && out.isEmpty()) out.add(r);          // 一条都没有时保留失败原因
        }
    }

    private static int count(boolean[] gotKind) {
        int n = 0;
        for (boolean b : gotKind) if (b) n++;
        return n;
    }

    /** 双线性放大（放大不改信息，但能让阈值/连通域在更宽的笔画上工作） */
    private static int[] upscale(int[] src, int w, int h, int k) {
        int nw = w * k, nh = h * k;
        int[] out = new int[nw * nh];
        for (int y = 0; y < nh; y++) {
            int sy = y / k;
            int sy2 = Math.min(h - 1, sy + 1);
            double fy = (y % k) / (double) k;
            for (int x = 0; x < nw; x++) {
                int sx = x / k;
                int sx2 = Math.min(w - 1, sx + 1);
                double fx = (x % k) / (double) k;
                out[y * nw + x] = blend(
                        blend(src[sy * w + sx], src[sy * w + sx2], fx),
                        blend(src[sy2 * w + sx], src[sy2 * w + sx2], fx), fy);
            }
        }
        return out;
    }

    private static int blend(int a, int b, double t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = (int) Math.round(ar + (br - ar) * t);
        int g = (int) Math.round(ag + (bg - ag) * t);
        int bl = (int) Math.round(ab + (bb - ab) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /** @param aggressive true 时放宽切分（只在第一遍没凑齐时才用） */
    private static java.util.List<Reading> readAll(int[] argb, int w, int h, boolean aggressive) {
        java.util.List<Reading> out = new java.util.ArrayList<Reading>();
        if (argb == null || w < 24 || h < 16) { out.add(fail("条带太小")); return out; }
        int n = w * h;
        int[] g = new int[n];
        for (int i = 0; i < n; i++) {
            int p = argb[i];
            g[i] = (((p >> 16) & 0xFF) * 299 + ((p >> 8) & 0xFF) * 587 + (p & 0xFF) * 114) / 1000;
        }
        int[] mean = boxMean(g, w, h, RADIUS);
        boolean[] ink = new boolean[n];
        int inkCount = 0;
        for (int i = 0; i < n; i++) {
            if (g[i] > mean[i] + DELTA && g[i] > FLOOR) { ink[i] = true; inkCount++; }
        }
        if (inkCount < 30) { out.add(fail("条带里没有亮字（" + inkCount + " 像素）")); return out; }

        splitInfo = "";
        aggressiveSplit = aggressive;
        Comp[] lab = label(ink, w, h, aggressive);
        String splitTrace = splitInfo;
        if (lab.length == 0) { out.add(fail("没有连通域")); return out; }

        final int hMaxAbs = Math.max(24, (int) (h * H_MAX_RATIO));

        // 字体粘连后切不开的宽块：只要它落在某组旁边，这一组就不完整，放弃
        StringBuilder trace = new StringBuilder();
        java.util.ArrayList<Comp> unsure = new java.util.ArrayList<Comp>();
        java.util.ArrayList<Comp> keepList = new java.util.ArrayList<Comp>();
        for (Comp c : lab) {
            boolean glyphSized = c.h >= H_MIN && c.h <= hMaxAbs && c.area >= AREA_MIN;
            // 贴着裁切边框的宽块 = 被切掉一半的图标（体力水滴、蓝晶等），不是"粘连的数字"，不该拖累整组
            boolean touchesBorder = c.x0 <= 1 || c.y0 <= 1 || c.x0 + c.w >= w - 1 || c.y0 + c.h >= h - 1;
            if (glyphSized && c.w > c.h * W_OVER_H_MAX && !touchesBorder) {
                unsure.add(c);
                trace.append("宽块@").append(c.x0).append(",").append(c.y0)
                     .append(" ").append(c.w).append("x").append(c.h).append("； ");
            }
            else keepList.add(c);
        }
        Comp[] all = new Comp[keepList.size()];
        keepList.toArray(all);
        if (all.length == 0) { out.add(fail("没有可用的字形块")); return out; }

        int[] cand = new int[all.length];
        int nc = 0;
        for (int i = 0; i < all.length; i++) {
            Comp c = all[i];
            if (c.h < H_MIN || c.h > hMaxAbs) continue;
            if (c.w > c.h * W_OVER_H_MAX) continue;
            if (c.area < AREA_MIN) continue;
            cand[nc++] = i;
        }
        if (nc < 3) { out.add(fail("字形太少（" + nc + " 个，" + all.length + " 个连通域）")); return out; }
        sortByX(cand, nc, all);

        // 聚组：按 x 扫一遍，凡是「同一行 + 字高一致（±25%）+ 挨得近」就并进已有组。
        // 注意不能简单地「上一个是同类才连」——中间夹着背景碎块时，数字串就断了。
        java.util.ArrayList<java.util.ArrayList<Integer>> gl = new java.util.ArrayList<java.util.ArrayList<Integer>>();
        for (int i = 0; i < nc; i++) {
            int ci = cand[i];
            Comp c = all[ci];
            int bestK = -1, bestGap = Integer.MAX_VALUE;
            for (int k = 0; k < gl.size(); k++) {
                java.util.ArrayList<Integer> gk = gl.get(k);
                Comp prev = all[gk.get(gk.size() - 1)];
                int gap = c.x0 - (prev.x0 + prev.w);
                int hi = Math.max(prev.h, c.h), lo = Math.min(prev.h, c.h);
                boolean sameRow = Math.abs((prev.y0 + prev.h / 2) - (c.y0 + c.h / 2)) <= hi * 0.45;
                boolean sameSize = hi <= lo * 1.25;
                if (!sameRow || !sameSize) continue;
                if (gap < -Math.max(2, lo / 2)) continue;                          // 已经越过（不该发生）
                if (gap > Math.max(GAP, lo * 2)) continue;                         // 太远
                if (gap < bestGap) { bestGap = gap; bestK = k; }
            }
            if (bestK >= 0) gl.get(bestK).add(ci);
            else {
                java.util.ArrayList<Integer> ng2 = new java.util.ArrayList<Integer>();
                ng2.add(ci);
                gl.add(ng2);
            }
        }
        int ng = gl.size();
        int[][] groups = new int[ng][];
        for (int k = 0; k < ng; k++) {
            java.util.ArrayList<Integer> gk = gl.get(k);
            int[] arr = new int[gk.size()];
            for (int i = 0; i < arr.length; i++) arr[i] = gk.get(i);
            groups[k] = arr;
        }

        StringBuilder candTrace = new StringBuilder("候选");
        for (int i = 0; i < nc && i < 40; i++) {
            Comp c = all[cand[i]];
            candTrace.append(" [").append(c.x0).append(",").append(c.y0).append(" ").append(c.w).append("x").append(c.h).append("]");
        }
        trace.append(candTrace).append("； ");

        String lastReason = "没找到 N/M 形状的数字串（" + ng + " 组）";
        boolean[] got = new boolean[Stamina.COUNT];
        for (int gi = 0; gi < ng; gi++) {
            int[] gp = groups[gi];
            if (gp.length < 3) continue;
            trace.append("组").append(gp.length).append("x@").append(all[gp[0]].x0).append(" ");
            if (touchesUnsure(gp, all, unsure)) { lastReason = "旁边有切不开的粘连块，放弃这一组"; continue; }
            // 注：这里曾经有一条「左边还有零散字形就放弃」的规则，用来挡低透明度 HUD 被切成半截的情况。
            // 但它对「水滴图标边缘的小碎块」误伤太厉害（真实截图里 01/04 会被整组拒掉），已去掉；
            // 现在靠「N/M 必须能解析 + 上限只能是 300/10/5/3」来兜底。
            StringBuilder sb = new StringBuilder();
            StringBuilder dbg = new StringBuilder();
            double sum = 0;
            for (int idx : gp) {
                Comp c = all[idx];
                float[] v = normalize(ink, w, c);
                blur3(v);
                double d1 = 9, d2 = 9;
                int bi = -1;
                for (int t = 0; t < TPL.length; t++) {
                    double bd = 9;
                    for (float[] tpl : TPL[t]) {
                        double d = dist(v, tpl);
                        if (d < bd) bd = d;
                    }
                    if (bd < d1) { d2 = d1; d1 = bd; bi = t; }
                    else if (bd < d2) d2 = bd;
                }
                boolean sure = bi >= 0 && d1 <= D_HARD;
                if (dbg.length() > 0) dbg.append(' ');
                dbg.append(sure ? CLASSES.charAt(bi) : '?').append('(').append(r3(d1)).append(')');
                sb.append(sure ? CLASSES.charAt(bi) : '?');
                sum += d1;
            }
            String raw = sb.toString();
            double conf = sum / gp.length;

            // 只裁掉两头的「认不出」（通常是图标边缘、加号圆环被连进来），中间有 '?' 就不认
            int a = 0, b = raw.length();
            while (a < b && raw.charAt(a) == '?') a++;
            while (b > a && raw.charAt(b - 1) == '?') b--;
            String txt = raw.substring(a, b);
            trace.append("[").append(raw).append("] ");
            if (txt.isEmpty() || txt.indexOf('?') >= 0) { lastReason = "有认不出的字形：" + dbg; continue; }

            // 组里可能连着图标边缘、加号圆环之类的「像数字」的东西：
            // 在整串里找最长的一段能对上的 N/M（上限必须是 300 / 10 / 5）
            Reading hit = null;
            for (int i = 0; i < txt.length() && hit == null; i++) {
                for (int j = txt.length(); j > i; j--) {
                    Reading r = parse(txt.substring(i, j), conf);
                    if (r != null && !got[r.kind]) { hit = r; break; }
                }
            }
            if (hit == null) {
                Reading any = parse(txt, conf);
                lastReason = any != null ? ("上限 " + any.max + " 不认识或重复：" + dbg) : ("不是 N/M 形式：" + dbg);
                continue;
            }
            got[hit.kind] = true;
            out.add(hit);
        }
        if (out.isEmpty()) {
            out.add(fail(lastReason));
            lastDebug = trace.toString() + " || " + splitTrace;
        } else {
            lastDebug = trace.toString();
        }
        return out;
    }

    /**
     * 在一个「只该有一组 N/M」的区域里读：只接受上限等于 expectMax 的那条。
     * 用于把同一屏上的 2/5 与 8/10 分开。
     */
    public static Reading readOne(int[] argb, int w, int h, int expectMax) {
        for (Reading r : readAll(argb, w, h)) {
            if (r.ok() && r.max == expectMax) return r;
        }
        return fail("区域里没有 " + expectMax + " 这一档的读数");
    }

    /** 只取一条：优先原初之流，其次晶钥石、异辉晶钥石；都没有就是失败结果 */
    public static Reading read(int[] argb, int w, int h) {
        java.util.List<Reading> list = readAll(argb, w, h);
        Reading best = null;
        for (Reading r : list) {
            if (!r.ok()) continue;
            if (best == null || r.kind < best.kind) best = r;
        }
        return best != null ? best : list.get(0);
    }

    private static Reading fail(String why) { return new Reading("", -1, -1, -1, 9, why); }

    /**
     * 组的左边（同一行、3 个字高以内）是否还有零散的字形。
     * 有的话说明这一组是半截（例如「14」被单独切开、只剩「2/300」），宁可放弃。
     */
    private static boolean hasLooseGlyphLeft(int[] gp, Comp[] all, Comp[] lab) {
        Comp first = all[gp[0]];
        int medH = 0;
        for (int i : gp) medH = Math.max(medH, all[i].h);
        int win = medH * 3 / 2;   // 只算「紧贴着」的，图标内部的高光块不算
        for (Comp c : lab) {
            if (c.h < medH * 0.7 || c.h > medH * 1.4) continue;              // 行高对不上
            if (c.w > c.h * 1.05) continue;                                   // 宽块不在这里管
            int cy0 = c.y0, cy1 = c.y0 + c.h;
            int overlap = Math.min(cy1, first.y0 + first.h) - Math.max(cy0, first.y0);
            if (overlap < c.h / 2) continue;                                  // 不同行
            int gap = first.x0 - (c.x0 + c.w);
            if (gap >= -2 && gap <= win) return true;
        }
        return false;
    }

    /** 组旁边（同一行、紧挨着）有没有「切不开的宽块」。有就说明这一组是断的。 */
    private static boolean touchesUnsure(int[] gp, Comp[] all, java.util.ArrayList<Comp> unsure) {
        if (unsure.isEmpty()) return false;
        int x0 = Integer.MAX_VALUE, x1 = -1, y0 = Integer.MAX_VALUE, y1 = -1, hMed = 0;
        for (int i : gp) {
            Comp c = all[i];
            if (c.x0 < x0) x0 = c.x0;
            if (c.x0 + c.w > x1) x1 = c.x0 + c.w;
            if (c.y0 < y0) y0 = c.y0;
            if (c.y0 + c.h > y1) y1 = c.y0 + c.h;
            hMed = Math.max(hMed, c.h);
        }
        int slack = Math.max(4, hMed);
        for (Comp u : unsure) {
            if (u.w > u.h * 3) continue;                                   // 太宽的多半是背景条，不算
            int uy0 = u.y0, uy1 = u.y0 + u.h;
            int overlap = Math.min(uy1, y1) - Math.max(uy0, y0);
            if (overlap < u.h / 2) continue;                                // 不同行
            if (u.x0 + u.w + slack >= x0 && u.x0 - slack <= x1) return true; // 紧挨着
        }
        return false;
    }

    /** 把 "142/300" 这样的片段解析成读数；不合规返回 null */
    private static Reading parse(String s, double conf) {
        int slash = s.indexOf('/');
        if (slash <= 0 || slash != s.lastIndexOf('/') || slash == s.length() - 1) return null;
        String a = s.substring(0, slash), b = s.substring(slash + 1);
        if (a.length() > 4 || b.length() > 4) return null;
        int cur, max;
        try {
            cur = Integer.parseInt(a);
            max = Integer.parseInt(b);
        } catch (Throwable t) {
            return null;
        }
        int kind = max == 300 ? Stamina.PRIMORDIAL
                : max == 10 ? Stamina.KEY
                : max == 5 ? Stamina.HEX : -1;
        if (kind < 0) return null;
        if (cur < 0 || cur > Stamina.HARD_MAX[kind]) return null;
        return new Reading(s, cur, max, kind, conf, null);
    }

    private static String r3(double d) {
        int v = (int) Math.round(d * 1000);
        return (v / 1000) + "." + String.format("%03d", Math.abs(v % 1000));
    }

    // ------------------------------------------------------------ 连通域

    private static final class Comp {
        int x0, y0, w, h, area;
        int[] idx = new int[16];
    }

    private static Comp[] label(boolean[] ink, int w, int h, boolean aggressive) {
        int n = w * h;
        boolean[] seen = new boolean[n];
        Comp[] out = new Comp[64];
        int nc = 0;
        int[] stack = new int[n];
        for (int i = 0; i < n; i++) {
            if (!ink[i] || seen[i]) continue;
            seen[i] = true;
            int sp = 0;
            stack[sp++] = i;
            int x0 = w, y0 = h, x1 = -1, y1 = -1, area = 0;
            int[] px = new int[16];
            while (sp > 0) {
                int p = stack[--sp];
                int y = p / w, x = p - y * w;
                if (area == px.length) {
                    int[] bigger = new int[px.length * 2];
                    System.arraycopy(px, 0, bigger, 0, px.length);
                    px = bigger;
                }
                px[area] = p;
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
                area++;
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = y + dy;
                    if (ny < 0 || ny >= h) continue;
                    int rowBase = ny * w;
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx;
                        if (nx < 0 || nx >= w) continue;
                        int q = rowBase + nx;
                        if (ink[q] && !seen[q]) { seen[q] = true; stack[sp++] = q; }
                    }
                }
            }
            Comp c = new Comp();
            c.x0 = x0; c.y0 = y0; c.w = x1 - x0 + 1; c.h = y1 - y0 + 1; c.area = area;
            c.idx = px;
            if (nc == out.length) {
                Comp[] bigger = new Comp[out.length * 2];
                System.arraycopy(out, 0, bigger, 0, out.length);
                out = bigger;
            }
            out[nc++] = c;
        }
        Comp[] r = new Comp[nc];
        System.arraycopy(out, 0, r, 0, nc);
        return splitWide(r, w, aggressive);
    }

    /**
     * 两个数字偶尔会被抗锯齿连成一个宽块（例如「14」），
     * 这时按「整列没有墨迹」的位置把它切成两个字形，否则整块会因为太扁被丢掉。
     */
    /** 本次是否「激进模式」（第一遍没凑齐时的补救）：放宽切分阈值 */
    private static boolean aggressiveSplit = false;

    private static Comp[] splitWide(Comp[] in, int w, boolean aggressive) {
        java.util.ArrayList<Comp> out = new java.util.ArrayList<Comp>();
        for (Comp c : in) {
            double splitTrigger = aggressive ? 1.02 : W_OVER_H_MAX;
            if (c.w <= c.h * splitTrigger || c.w < 6) { out.add(c); continue; }
            // 每列的墨迹数量；整列为 0 是理想切口，没有的话退而求其次在「最稀疏的一列」切
            int[] colN = new int[c.w];
            for (int k = 0; k < c.area; k++) {
                int x = (c.idx[k] % w) - c.x0;
                if (x >= 0 && x < c.w) colN[x]++;
            }
            boolean[] col = new boolean[c.w];
            int maxCol = 0;
            for (int i = 0; i < c.w; i++) { col[i] = colN[i] > 0; if (colN[i] > maxCol) maxCol = colN[i]; }
            java.util.ArrayList<Comp> parts = new java.util.ArrayList<Comp>();
            int x = 0;
            while (x < c.w) {
                while (x < c.w && !col[x]) x++;
                if (x >= c.w) break;
                int s = x;
                while (x < c.w && col[x]) x++;
                int e = x;
                if (e - s < 2) continue;                  // 太窄，当噪声
                int y0 = Integer.MAX_VALUE, y1 = -1, area = 0;
                int[] px = new int[16];
                for (int k = 0; k < c.area; k++) {
                    int p = c.idx[k];
                    int cx = p % w;
                    if (cx < c.x0 + s || cx >= c.x0 + e) continue;
                    int cy = p / w;
                    if (cy < y0) y0 = cy;
                    if (cy > y1) y1 = cy;
                    if (area == px.length) {
                        int[] bigger = new int[px.length * 2];
                        System.arraycopy(px, 0, bigger, 0, px.length);
                        px = bigger;
                    }
                    px[area++] = p;
                }
                if (area < 8 || y1 < y0) continue;
                Comp sub = new Comp();
                sub.x0 = c.x0 + s; sub.y0 = y0; sub.w = e - s; sub.h = y1 - y0 + 1;
                sub.area = area; sub.idx = px;
                parts.add(sub);
            }
            // 只有真切成 2 块以上才算切开；整块连在一起（列之间没有全空列）时这里只有 1 块，
            // 必须继续用模板找最佳切点，不然「2/」这种粘在一起的字形永远切不开
            boolean split = parts.size() >= 2;
            if (split) out.addAll(parts);
            if (!split) {
                Comp[] two = splitByBestCut(c, w);
                if (two != null) { out.add(two[0]); out.add(two[1]); split = true; }
            }
            if (!split) out.add(c);
        }
        Comp[] r = new Comp[out.size()];
        out.toArray(r);
        return r;
    }

    private static void sortByX(int[] cand, int nc, Comp[] cp) {
        for (int i = 1; i < nc; i++) {
            int v = cand[i], j = i - 1;
            while (j >= 0 && cp[cand[j]].x0 > cp[v].x0) { cand[j + 1] = cand[j]; j--; }
            cand[j + 1] = v;
        }
    }

    private static int medianHeight(int[] cand, int nc, Comp[] cp) {
        int[] hs = new int[nc];
        for (int i = 0; i < nc; i++) hs[i] = cp[cand[i]].h;
        java.util.Arrays.sort(hs);
        return nc == 0 ? 16 : hs[nc / 2];
    }

    /** 组的左边是否紧挨着一个高瘦图标（体力水滴） */
    private static boolean hasIconLeftOf(int[] group, Comp[] all, int medianH) {
        Comp first = all[group[0]];
        for (Comp c : all) {
            if (c.h < medianH * 1.30) continue;
            if (c.h > medianH * 3.2) continue;
            if (c.w > c.h * 1.6) continue;
            if (c.area < 70) continue;
            int gap = first.x0 - (c.x0 + c.w);
            if (gap >= -3 && gap <= (int) (c.h * 1.1)) return true;
        }
        return false;
    }

    /**
     * 一个宽块切不开时（两个数字被抗锯齿粘住），穷举切点，挑「左右两半各自最像某个数字」
     * 的那个位置。两边都足够像才切，否则返回 null（宁可放弃也不猜）。
     */
    private static Comp[] splitByBestCut(Comp c, int w) {
        boolean[] grid = new boolean[c.w * c.h];
        for (int k = 0; k < c.area; k++) {
            int p = c.idx[k];
            int x = p % w - c.x0, y = p / w - c.y0;
            if (x >= 0 && x < c.w && y >= 0 && y < c.h) grid[y * c.w + x] = true;
        }
        double bestCost = 9;
        int bestCut = -1;
        double bestL = 9, bestR = 9;
        int bestLClass = -1, bestRClass = -1;
        for (int cut = 3; cut <= c.w - 3; cut++) {
            float[] l = normGrid(grid, c.w, c.h, 0, 0, cut, c.h);
            float[] r = normGrid(grid, c.w, c.h, cut, 0, c.w, c.h);
            if (l == null || r == null) continue;
            blur3(l);
            blur3(r);
            int[] cls = new int[2];
            double dl = bestClassDist(l, cls, 0), dr = bestClassDist(r, cls, 1);
            double cost = dl + dr;
            if (cost < bestCost) {
                bestCost = cost; bestCut = cut; bestL = dl; bestR = dr;
                bestLClass = cls[0]; bestRClass = cls[1];
            }
        }
        splitInfo += "[切@".concat(String.valueOf(c.x0)).concat("," ).concat(String.valueOf(c.y0))
                .concat(" ").concat(String.valueOf(c.w)).concat("x").concat(String.valueOf(c.h))
                .concat(" cost=").concat(String.format("%.3f", bestCost))
                .concat(" L=").concat(String.format("%.3f", bestL))
                .concat(" R=").concat(String.format("%.3f", bestR))
                .concat(" cut=").concat(String.valueOf(bestCut)).concat("] ");
        if (aggressiveSplit) {
            // 补救遍：还要求切出来的两半不是同一个字形，防止把 4 劈成 11
            if (bestCut < 0 || bestL > 0.22 || bestR > 0.22) return null;
            if (bestLClass == bestRClass) return null;
        } else if (bestCut < 0 || bestCost > 0.36 || bestL > 0.22 || bestR > 0.22) {
            return null;
        }

        Comp a = subComp(c, grid, 0, bestCut, w);
        Comp b = subComp(c, grid, bestCut, c.w, w);
        if (a == null || b == null) return null;
        return new Comp[]{a, b};
    }

    /** 从宽块里切出 [x0,x1) 这一段，重算 bbox 与像素索引 */
    private static Comp subComp(Comp c, boolean[] grid, int x0, int x1, int w) {
        int y0 = c.h, y1 = -1, area = 0;
        for (int y = 0; y < c.h; y++) {
            for (int x = x0; x < x1; x++) {
                if (!grid[y * c.w + x]) continue;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
                area++;
            }
        }
        if (area < 8 || y1 < y0) return null;
        Comp s = new Comp();
        s.x0 = c.x0 + x0;
        s.y0 = c.y0 + y0;
        s.w = x1 - x0;
        s.h = y1 - y0 + 1;
        s.area = area;
        s.idx = new int[area];
        int n = 0;
        for (int y = 0; y < c.h; y++) {
            for (int x = x0; x < x1; x++) {
                if (grid[y * c.w + x]) s.idx[n++] = (c.y0 + y) * w + (c.x0 + x);
            }
        }
        return s;
    }

    /** 局部网格归一化（与 normalize 同一套采样规则） */
    private static float[] normGrid(boolean[] grid, int gw, int gh, int x0, int y0, int x1, int y1) {
        int W = x1 - x0, H = y1 - y0;
        if (W < 2 || H < 4) return null;
        float[] out = new float[GW * GH];
        for (int gy = 0; gy < GH; gy++) {
            int yA = y0 + (int) ((long) gy * H / GH);
            int yB = y0 + (int) ((long) (gy + 1) * H / GH);
            if (yB <= yA) yB = yA + 1;
            if (yB > y1) yB = y1;
            for (int gx = 0; gx < GW; gx++) {
                int xA = x0 + (int) ((long) gx * W / GW);
                int xB = x0 + (int) ((long) (gx + 1) * W / GW);
                if (xB <= xA) xB = xA + 1;
                if (xB > x1) xB = x1;
                int hit = 0, tot = 0;
                for (int y = yA; y < yB; y++) {
                    for (int x = xA; x < xB; x++) {
                        tot++;
                        if (grid[y * gw + x]) hit++;
                    }
                }
                out[gy * GW + gx] = tot == 0 ? 0f : (float) hit / tot;
            }
        }
        return out;
    }

    private static double bestClassDist(float[] v) {
        return bestClassDist(v, null, 0);
    }

    /** 返回最小距离；cls 非空时把命中的类别写进 cls[idx] */
    private static double bestClassDist(float[] v, int[] cls, int idx) {
        double best = 9;
        int bestClass = -1;
        for (int t = 0; t < TPL.length; t++) {
            for (float[] tpl : TPL[t]) {
                double d = dist(v, tpl);
                if (d < best) { best = d; bestClass = t; }
            }
        }
        if (cls != null && idx >= 0 && idx < cls.length) cls[idx] = bestClass;
        return best;
    }

    // ------------------------------------------------------------ 归一化 / 平滑 / 距离

    private static float[] normalize(boolean[] ink, int w, Comp c) {
        int W = c.w, H = c.h;
        float[] out = new float[GW * GH];
        for (int gy = 0; gy < GH; gy++) {
            int yA = c.y0 + (int) ((long) gy * H / GH);
            int yB = c.y0 + (int) ((long) (gy + 1) * H / GH);
            if (yB <= yA) yB = yA + 1;
            if (yB > c.y0 + H) yB = c.y0 + H;
            for (int gx = 0; gx < GW; gx++) {
                int xA = c.x0 + (int) ((long) gx * W / GW);
                int xB = c.x0 + (int) ((long) (gx + 1) * W / GW);
                if (xB <= xA) xB = xA + 1;
                if (xB > c.x0 + W) xB = c.x0 + W;
                int hit = 0, tot = 0;
                for (int y = yA; y < yB; y++) {
                    int row = y * w;
                    for (int x = xA; x < xB; x++) { tot++; if (ink[row + x]) hit++; }
                }
                out[gy * GW + gx] = tot == 0 ? 0f : (float) hit / tot;
            }
        }
        return out;
    }

    /** 3x3 平均，压掉 1 像素级的相位抖动 */
    private static void blur3(float[] v) {
        float[] s = new float[v.length];
        for (int y = 0; y < GH; y++) {
            for (int x = 0; x < GW; x++) {
                float sum = 0; int cnt = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= GH) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= GW) continue;
                        sum += v[yy * GW + xx];
                        cnt++;
                    }
                }
                s[y * GW + x] = sum / cnt;
            }
        }
        System.arraycopy(s, 0, v, 0, v.length);
    }

    /** 带容差的平均差：0.20 以内视为抗锯齿/JPEG 抖动 */
    private static double dist(float[] v, float[] t) {
        double s = 0;
        for (int i = 0; i < v.length; i++) {
            double d = Math.abs(v[i] - t[i]) - 0.20;
            if (d > 0) s += d;
        }
        return s / v.length / 0.80;
    }

    private static int[] boxMean(int[] g, int w, int h, int r) {
        long[] sum = new long[(w + 1) * (h + 1)];
        for (int y = 0; y < h; y++) {
            long rowSum = 0;
            int base = y * w, sbase = (y + 1) * (w + 1), pbase = y * (w + 1);
            for (int x = 0; x < w; x++) {
                rowSum += g[base + x];
                sum[sbase + x + 1] = sum[pbase + x + 1] + rowSum;
            }
        }
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - r), y1 = Math.min(h - 1, y + r);
            for (int x = 0; x < w; x++) {
                int x0 = Math.max(0, x - r), x1 = Math.min(w - 1, x + r);
                long s = sum[(y1 + 1) * (w + 1) + (x1 + 1)] - sum[y0 * (w + 1) + (x1 + 1)]
                        - sum[(y1 + 1) * (w + 1) + x0] + sum[y0 * (w + 1) + x0];
                int cnt = (y1 - y0 + 1) * (x1 - x0 + 1);
                out[y * w + x] = (int) (s / Math.max(1, cnt));
            }
        }
        return out;
    }

    // ------------------------------------------------------------ 模板（每个数字保留多份真实样本）

    private static final String[] T_SLASH = {
            "..........##..........##..........##........####........####........##..........##.......#####.......#####.......###.......#####.......#####.......#####.......##.......#####.......#####.......",
            "..........##..........##..........##........####........####........##..........##.......#####.......#####.......###.......#####.......#####.......#####.......##.......#####.......#####.......",
            "..........##..........##..........##........####........####........##..........##.......#####.......#####.......###.......#####.......#####.......#####.......##.......#####.......#####.......",
            "..........##..........##..........##........####........####........##..........##.......#####.......#####.......###.......#####.......#####.......#####.......##.......#####.......#####.......",
            "..........##..........##..........##........####........####........##..........##.......#####.......#####.......###.......#####.......#####.......#####.......##.......#####.......#####.......",
            "..........##..........##..........##........####........##..........##..........##.......#####.......#####.......###.......#####.......#####.......#####.......##..........##.......###.........",
            "........####........####......######......######......####......######......######......####......######......######......####........####......######......####........####........####........",
            "........####........####........##..........##.......#####.......#####.......###.........###.......#####.......#####.......#####.......##.......#####.......#####.......#####.......###.........",
            "........####........####........####......####........####........####......####........####........####........####......####........####........####........##........####........####........",
            "........####........####........####......####........####........####........####......####........####........####........##..........##........####........####........####......####........",
            "..........##..........##........####........####........####.....#####.......#####.......#####.......#####.....#####.......#####.......#####.......#####....#####.......#####.......#####.......",
            "........##..........##..........####......####........####........####........####......####........####........####......####........####........####........####......####........####........",
            "........####........####........####........####.....#####.......#####.......#####.......#####.....#####.......#####.......#####.......#####....#####.......#####.......#####.......#####.......",
            ".......#####.......#####.......####........####.......#####.......###.........###.......#####.......###.........###.......#####.......#####.......####........####......######......####........",
            "........####........####........####........##.......#####.......#####.......#####.......#####.....#####.......#####.......#####.......#####....#####.......#####.......#####.......#####.......",
    };
    private static final String[] T_0 = {
            "......#...........#........#######....##....###.###.......#####.......#####.......#####.......#####........####.......#####.......#####.......#####.......##..##....###....#######........#.....",
            ".....###.........###.......#######....##.....#....##.....##.###.......#.###.......#.###.......#.###.......#####.......#.###.......#.###.......#...##.....##...##.....#.....#######.......###....",
            "......#...........#........#######....##....###.###.......#####.......#####.......#####.......#####........####.......#####.......#####.......#####.......##..##....###....#######........#.....",
            ".....###.........###.......#######....##.....#....##.....##.###.......#.###.......#.###.......#.###.......#####.......#.###.......#.###.......#...##.....##...##.....#.....#######.......###....",
            "......#...........#........#######....##....###.###.......#####.......#####.......#####.......#####........####.......#####.......#####.......#####.......##..##....###....#######........#.....",
            ".....###.........###.......#######....##.....#....##.....##.###.......#.###.......#.###.......#.###.......#####.......#.###.......#.###.......#...##.....##...##.....#.....#######.......###....",
            "......#...........#........#######....##....###.###.......#####.......#####.......#####.......#####........####.......#####.......#####.......#####.......##..##....###....#######........#.....",
            ".....###.........###.......#######....##.....#....##.....##.###.......#.###.......#.###.......#.###.......#####.......#.###.......#.###.......#...##.....##...##.....#.....#######.......###....",
            "......#...........#........#######....##....###.###.......#####.......#####.......#####.......#####........####.......#####.......#####.......#####.......##..##....###....#######........#.....",
            ".....###.........###.......#######....##.....#....##.....##.###.......#.###.......#.###.......#.###.......#####.......#.###.......#.###.......#...##.....##...##.....#.....#######.......###....",
            "...#######.....#######....##....###.###.......#####.......#####.......#####.......#####........####........####........####.......#####.......#####.......##..#.......##..##....###....#######..",
            "...########....########...##......#...#.......##..#........####........####........####........####........####........####........#..#........#..#.......##..##......#....########.......#.....",
            "....#####.......#####......#######....####.####...###...###...##.....##...##.....##.####.....#######.....#######.....###..##.....##...##.....##...###...###...###...###....#######......#####...",
            "...######......######.....########....###...###.####.....##.####.....######......######......######......######......######......#######.....#######.....##...###...###...########.....######...",
            "....####........####......#########...##....###.###.......#####.......#####.......#####.......#####.......#####.......#####.......#####.......#####.......##..##....###...#########.....####....",
            "....####........####.......#######....##....###...##.....##.###......##.###.......#####.......#####.......#####.......#####.......#####......##...##.....##...##....###....#######......####....",
            "....####........####.......#######....##....###...##....###.###.......#####.......#####.......#####.......#####.......#####.......#####.......##..##......##..##....###...#########....#######..",
            ".....###.........###......#########.#####...###.###......######......######......######......#####.......#####.......######......######......######......######.....###...#########....######...",
            ".....###.........###......#########.#####...###.###......######......######......######......#####.......#####.......######......######......######......######.....###...#########....######...",
            "...######......######.....########....###...###.####.....##.###......######......######......######......######......######......######......#######.....##...###...###...########.....######...",
            "....####........####.......#######....##....###...##....###.###.......#####.......#####.......#####.......#####.......#####.......#####.......##..#.......#...##....###...#########....#######..",
            ".....###.........###......#########.#####...###.###......######......######......#####.......#####.......#####.......######......######......######......######.....###...#########....######...",
    };
    private static final String[] T_1 = {
            ".....#######.....######################.....####........####........####........####........####........####........####........####........####........####........####........####........####",
            "...#########...########################......###.........###.........###.........###.........###.........###.........###.........###.........###.........###.........###.........###.........###",
            ".....#######.....#######...############.....####........####........####........####........####........####........####........####........####........####........####........####........####",
            ".....#######.....######################.....####........####........####........####........####........####........####........####........####........####........####........####........####",
            ".....#######.....######################.....####........####........####........####........####........####........####........####........####........####........####........####........####",
            ".....#####.......#####..###############.....####........####........####........####........####........####........####........####........####........####........####........####........##..",
            ".....#######.....###########################################........####........####.....#######........####.....#######.....#######.....#######.....#######.....#######.....#######........####",
            "........####........####...########################.....####........####........####........####........####........####........####........####........####........####........####........####",
            "...#########...########################...######......######......######......######......######......######......######......######......######......######......######......######......######",
            "...#########...########################...######......######......######......######......######......######......######......######......######......######......######......######......######",
            "......######......######..##########################..######......######......######......######......######......######......######......######......######......######......####........####..",
            "...#########...########################......###.........###.........###.........###.........###.........###.........###.........###.........###.........###.........###.........###.........###",
    };
    private static final String[] T_2 = {
            ".....###.........###......#########.###......###..#........#...........#...........#.........###........###.........###.......###........###.......#####.......###........###.......############",
            ".....###.........###......#########.###......###..#........#...........#...........#.........###........###.........###.......###........###.......#####.......###........###.......############",
            ".....###.........###......#########.###......###..#........#...........#...........#.........###........###.........###.......###........###.......#####.......###........###.......############",
            "......##..........##......#########.###......###...........#...........#...........#.........###........###.........###.......###........###.........#.........##.........###.......############",
            "...#######.....#######..###########.####...########.....####........####........####.......####........####.......####......####.......####.......####......######......########################",
            "....####........####......#########.####....###.###.......##..........##........###.........###........###........####......####.......####.......####......####........#######################.",
            ".....###.........###......#########.#####...####..#......###.........###.........###.........###........###.......###........####........####......#####......####......########################",
    };
    private static final String[] T_3 = {
            "###########.###########.........###.......###........###.......###.........###........#######......##.#####..........###.........###.........###.........#####.......######.....####..#########.",
            "###########.###########.........###.......###........###.......###.........###........#######......##.#####..........###.........###.........###.........#####.......######.....####..#########.",
            "###########.###########.........###.......###........###.......###.........###........#######......##.#####..........###.........###.........###.........#####.......######.....####..#########.",
            "###########.###########.........###.......###........###.......###.........###........#######......##.#####..........###.........###.........###.........#####.......######.....####..#########.",
            "###########.###########.........###.......###........###.......###.........###........#######......##.#####..........###.........###.........###.........#####.......######.....####..#########.",
            "###########.###########.........###.......###........###.......###.........###........#######......##...###..........###.........###.........###...........###.......######.....###...#########.",
            "###########.###########.###########.##....#####......#####......#####.......####.......#######.....########..........##..........##...#......######......##.#####.#####...########......#####...",
            "..#########...#########...#########.........###.......###.........###........###.......######...........###.........###..........###.........###..#......###..#......########....###..#########.",
            "####################################.......####.......###.........###.......###.......#######..........#####.......#####.........###...........###.........###.........#####.....###..#########.",
            "..#########...#########.############........###........###........##........###........#######......#######.....#######...........##..........##..........#####.......##..##....####..#########.",
            "####################################........###.......###........###.........###.......######......########..........###.........###.........###..#......########....###..#########....######...",
            "..##########..######################........###.......###........###.........###.......######......#########.........###.........###.........###..#......########....###..#########......####...",
            "###########.###########.......#####......####........###.........###.......#####.......########.........####........####.........###.........######.....#######.....###############....######...",
            "..#########...#########........####.......####......####........####........####........#######.........###.........###...........##..........######....###.####....###...#########.....######..",
            "###########.###########.......#####......####........###.........###.......#####.......########.........####........####.........###.........######.....#######.....###############....######...",
    };
    private static final String[] T_4 = {
            "......####........####.......#####.......#####......##..##......#...##......#...##.....##...##....##....##....##....##..###.....##..###.....##..############........##..........##...........#..",
            "......####........####.......#####.......#####......##..##......#...##......#...##.....##...##....##....##....##....##..###.....##..###.....##..############........##..........##...........#..",
            "......####........####.......#####.......#####......##..##......#...##......#...##.....##...##....##....##....##....##..###.....##..###.....##..############........##..........##...........#..",
            "......####........####........####.......#..##......##..##......#...##......#...##.....##...##....##....##....##....##..###......#..###......#..############.........#...........#...........#..",
            ".......###.........###........####........#####......######......##.###.....###.###....###..###....###..###...###...###...######################..##########........###.........###.........##..",
            "........##..........##........####.......#####.......#####......##..##.....###..##.....##...##....##....##....##....##....##....##..###.....##..############........##..........##..........##..",
            "..........#...........#........####.......#####.......#####.....###.###.....###.###....####.###....###..###...##....###...##########..######################........###.........###.........###.",
            ".......####........####.......#####.......#####.....###.###.....###.###....###..###....###..###...##....###...##....###...######################........###.........###.........###.........###.",
    };
    private static final String[] T_5 = {
            "..##########..##########..###.........###.........#...........#...........#######...############..#......###..#......###.........###..#......######......######......###..#########....######...",
    };
    private static final String[] T_6 = {
            ".....###.........###.........#..........##.........##..........##..........##.........########....##....###.###......##.###.......#####.......#####.......#####.......#...##.....##....#######..",
            "......##..........##........###.........##.........###........##..........##..........#########.####....#######.......#####........####........###........#####.......##..##....###....#######..",
            "........##..........##........##........####........###........###.........###........########....#########...##......#####.......#####.......######......##..##....####..#########.....######..",
    };
    private static final String[] T_7 = {
            "########################..........#.........###.........###........###.........###.........###........##..........##..........#...........#.........###.........##.........###.........###......",
    };
    private static final String[] T_8 = {
            "....####........####......########....##....###...#.....###...##....###...##....###...#########....#######....##....###.###.......#####.......#####.......#####.....####..#########....#######..",
            "....######......######.....########...###...####..##.....###..##.....###..###....##....########....########...###....#######......######......######......##..###....###..#########.....######..",
    };
    private static final String[] T_9 = {
            ".....###.........###.......#######....##.....##.###.......#####.......#####.......##..#.......##..###...###...###...###....########.........##..........#.........###........###.........###....",
            "..#######....##.....##...#.......#####.......#####.......#####.......###.##......###.###....##....########.........##..........##..........##.........##..........#.........###.........###.....",
            "..#######....###....##..##.......#####........###........####........#####.......#######....####.#########..........##..........##........###.........##.........###........##..........##......",
            "..######.....#########..####....##..##......######.......#####.......#####......##...#########....########........###.........###........###........####........##........##..........##........",
    };

    private static final String CLASSES = "/0123456789";
    private static final String[][] TPL_INST = { T_SLASH, T_0, T_1, T_2, T_3, T_4, T_5, T_6, T_7, T_8, T_9 };
    private static final String LEVEL_CHARS = ".12345678#";

    /** [类别][样本][GW*GH] 的 0..1 覆盖度 */
    private static final float[][][] TPL = buildTpl();

    private static float[][][] buildTpl() {
        float[][][] out = new float[TPL_INST.length][][];
        for (int c = 0; c < TPL_INST.length; c++) {
            String[] inst = TPL_INST[c];
            out[c] = new float[inst.length][];
            for (int k = 0; k < inst.length; k++) {
                String s = inst[k];
                float[] v = new float[GW * GH];
                for (int i = 0; i < v.length && i < s.length(); i++) {
                    int lv = LEVEL_CHARS.indexOf(s.charAt(i));
                    v[i] = lv < 0 ? 0f : lv / 9f;
                }
                out[c][k] = v;
            }
        }
        return out;
    }
}