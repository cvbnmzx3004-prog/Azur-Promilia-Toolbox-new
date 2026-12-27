package azptool;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * 命令行入口。四个动作：detect（体检）/ patch（备份+打补丁）/ restore（回退）/ verify（校验）。
 * 只碰 <resDir>/ManifestFiles 与 <resDir>/BundleFiles 两个白名单目录。
 */
public class Main {

    static final String BACKUP_MANIFEST = "azp_backup.txt";

    public static void main(String[] args) throws IOException {
        if (args.length >= 1 && args[0].equals("selftest")) { try { SelfTest.run(); } catch (Exception e) { e.printStackTrace(); } return; }
        if (args.length < 2) { usage(); return; }
        Path res = Paths.get(args[1]);
        switch (args[0]) {
            case "detect": detect(res); break;
            case "patch": patch(res, Paths.get(args[2])); break;
            case "restore": restore(res, Paths.get(args[2])); break;
            case "repair":  repair(res, Paths.get(args[2])); break;
            default: usage();
        }
    }

    static void usage() {
        System.out.println("用法：");
        System.out.println("  detect  <default_package 目录>");
        System.out.println("  patch   <default_package 目录> <备份目录>");
        System.out.println("  restore <default_package 目录> <备份目录>");
        System.out.println("  repair  <default_package 目录> <备份目录>   （回退→校验→重打→校验）");
        System.out.println("  selftest   （用内置样本自检）");
    }

    static Path bundles(Path res) { return res.resolve("BundleFiles"); }
    static Path manifests(Path res) { return res.resolve("ManifestFiles"); }

    static String readVersion(Path res) {
        Path m = manifests(res);
        if (!Files.isDirectory(m)) return "未知";
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(m, "*.bytes")) {
            for (Path p : ds) {
                String n = p.getFileName().toString();
                java.util.regex.Matcher mt = java.util.regex.Pattern.compile("(\\d{6,})").matcher(n);
                if (mt.find()) return mt.group(1);
            }
        } catch (IOException ignored) { }
        return "未知";
    }

    static List<Path> listR(Path dir) throws IOException {
        List<Path> l = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) if (p.toString().toLowerCase().endsWith(".r")) l.add(p);
        }
        Collections.sort(l);
        return l;
    }

    // ---------------- detect ----------------
    static void detect(Path res) throws IOException {
        System.out.println("资源目录: " + res);
        System.out.println("资源版本: " + readVersion(res));
        if (!Files.isDirectory(bundles(res))) { System.out.println("找不到 BundleFiles"); return; }
        int files = 0, containers = 0, comps = 0, patchedContainers = 0, patchedComps = 0;
        for (Path p : listR(bundles(res))) {
            files++;
            byte[] d = Files.readAllBytes(p);
            Engine.FileResult r = Engine.scan(d, p.getFileName().toString());
            if (r.components == 0) continue;
            containers++;
            comps += r.components;
            int done = 0;
            for (Engine.SegResult sr : r.segs) {
                Segment s = Segment.parse(d, sr.offset, sr.size);
                for (int[] c : Engine.findComponents(s.plain)) {
                    boolean all = true;
                    for (String f : VoidComponent.FIELDS.keySet())
                        if (Math.abs(VoidComponent.readFloat(s.plain, c[0], f) - VoidComponent.TARGETS.get(f)) > 1e-6f) { all = false; break; }
                    if (all) done++;
                }
            }
            patchedComps += done;
            if (done == r.components) patchedContainers++;
            System.out.printf("  %-32s 组件=%-3d 已改=%-3d %s%n", r.name, r.components, done,
                    done == r.components ? "[已打补丁]" : (done == 0 ? "[官方原版]" : "[部分]"));
        }
        System.out.println("----");
        System.out.printf("扫描 %d 个文件，命中 %d 个容器 / %d 个组件；其中 %d 个容器已打补丁（%d/%d 组件）%n",
                files, containers, comps, patchedContainers, patchedComps, comps);
        if (patchedContainers == 0) System.out.println("结论：当前是官方原版。");
        else if (patchedContainers == containers) System.out.println("结论：补丁已完整生效。");
        else System.out.println("结论：补丁不完整，建议用 restore 回退后重新 patch。");
    }

    // ---------------- patch ----------------
    static void patch(Path res, Path backup) throws IOException {
        Path bf = bundles(res);
        Files.createDirectories(backup);
        List<String> man = new ArrayList<>();
        man.add("# 反虚化工具备份清单");
        man.add("version=" + readVersion(res));
        man.add("# 文件\t字节\tCRC32");

        int containers = 0, comps = 0, failed = 0;
        for (Path p : listR(bf)) {
            byte[] d = Files.readAllBytes(p);
            Engine.FileResult r = Engine.patch(d, p.getFileName().toString());
            if (r.components == 0) continue;
            containers++;
            comps += r.components;
            // 备份原文件（若还没备份过）
            Path bk = backup.resolve(p.getFileName());
            if (!Files.exists(bk)) Files.write(bk, d);
            man.add(String.format("%s\t%d\t%08x", p.getFileName(), d.length, CrcFix.of(d)));
            // 写回
            Files.write(p, r.patched);
            boolean ok = r.sizeOk && r.crcOk;
            StringBuilder sb = new StringBuilder();
            for (Engine.SegResult sr : r.segs) if (sr.error != null) sb.append("#").append(sr.index).append(" ").append(sr.error).append("; ");
            if (!ok || sb.length() > 0) failed++;
            System.out.printf("%-32s 组件=%-3d 改段=%-3d 长度=%s CRC=%s%s%n",
                    r.name, r.components, r.changedSegments, r.sizeOk, r.crcOk, sb.length() > 0 ? "  问题: " + sb : "");
        }
        Files.write(backup.resolve(BACKUP_MANIFEST), man, StandardCharsets.UTF_8);
        System.out.println("----");
        System.out.printf("完成：容器 %d，组件 %d，异常 %d；备份在 %s%n", containers, comps, failed, backup.toAbsolutePath());
    }

    /** 修复：先用备份还原成官方原版并校验，再重新打补丁并校验。 */
    static void repair(Path res, Path backup) throws IOException {
        System.out.println("== 1/3 回退到官方原版 ==");
        restore(res, backup);
        System.out.println("== 2/3 重新打补丁 ==");
        patch(res, backup);
        System.out.println("== 3/3 结果 ==");
        detectSummary(res);
    }

    static void detectSummary(Path res) throws IOException {
        int files = 0, containers = 0, comps = 0, patchedContainers = 0, patchedComps = 0;
        for (Path p : listR(bundles(res))) {
            files++;
            byte[] d = Files.readAllBytes(p);
            Engine.FileResult r = Engine.scan(d, p.getFileName().toString());
            if (r.components == 0) continue;
            containers++;
            comps += r.components;
            int done = 0;
            for (Engine.SegResult sr : r.segs) {
                Segment s = Segment.parse(d, sr.offset, sr.size);
                for (int[] c : Engine.findComponents(s.plain)) {
                    boolean all = true;
                    for (String f : VoidComponent.FIELDS.keySet())
                        if (Math.abs(VoidComponent.readFloat(s.plain, c[0], f) - VoidComponent.TARGETS.get(f)) > 1e-6f) { all = false; break; }
                    if (all) done++;
                }
            }
            patchedComps += done;
            if (done == r.components) patchedContainers++;
        }
        System.out.printf("容器 %d / 组件 %d；已打补丁的容器 %d（%d/%d 组件）%n", containers, comps, patchedContainers, patchedComps, comps);
        System.out.println(patchedComps == comps ? "结论：补丁已完整生效。" : "结论：仍有组件未生效，请检查上面的异常行。");
    }

    // ---------------- restore ----------------
    static void restore(Path res, Path backup) throws IOException {
        Path bf = bundles(res);
        Path man = backup.resolve(BACKUP_MANIFEST);
        if (!Files.exists(man)) { System.out.println("备份清单不存在：" + man); return; }
        List<String> lines = Files.readAllLines(man, StandardCharsets.UTF_8);
        int ok = 0, bad = 0;
        for (String ln : lines) {
            if (ln.startsWith("#") || ln.trim().isEmpty()) continue;
            String[] f = ln.split("\t");
            if (f.length < 3) continue;
            Path src = backup.resolve(f[0]);
            Path dst = bf.resolve(f[0]);
            if (!Files.exists(src)) { System.out.println("缺少备份文件: " + f[0]); bad++; continue; }
            byte[] d = Files.readAllBytes(src);
            int want = (int) Long.parseLong(f[2], 16);
            if (CrcFix.of(d) != want) { System.out.println("备份文件 CRC 不符: " + f[0]); bad++; continue; }
            Files.write(dst, d);
            boolean good = Files.size(dst) == d.length && CrcFix.of(Files.readAllBytes(dst)) == want;
            if (good) ok++; else bad++;
        }
        System.out.printf("回退完成：成功 %d，异常 %d%n", ok, bad);
        if (bad == 0) System.out.println("已恢复为官方原版；如需重新打补丁，再执行 patch。");
    }
}
