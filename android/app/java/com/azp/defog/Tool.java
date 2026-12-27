package com.azp.defog;

import azptool.*;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 把引擎包成“对着手机目录干活”的样子。只碰白名单目录。 */
public final class Tool {

    public interface Log { void line(String s); }

    /** 已知的虚化容器（名字跨版本稳定；新版本若改名，用深度扫描兜底） */
    public static final String[] KNOWN = {
            "gxofdo9kn7kgwptf2q.r", "g2cxbdurq0jli0eknevg3a.r", "bkno9kbjhdeliwfmfgjpow.r",
            "h1gsdqkdetu4d9amqcssaa.r", "wydb51x14lzj4a2xh7knoq.r", "iqppnyjlbemevbr7jqa.r",
            "hapiajqpkoorueq2xfiobg.r", "8tozwecshemfdkjkktzq.r", "xoh2hpval5gactnxjwkma.r",
            "bpl0x65wcxkilxrqjcw3q.r", "poy6otqmsloywfql9wxapq.r", "fdpznpfmuskfdj9raq4oza.r",
            "fe3wwciqbdv4qdl9srfqjq.r", "qfmymfztscn20eq53nsyg.r"
    };

    public static final class Pkg {
        public String id, name, pkg;
        public Pkg(String id, String name, String pkg) { this.id = id; this.name = name; this.pkg = pkg; }
    }

    public static final Pkg[] PKGS = {
            new Pkg("cn", "安卓国服", "com.manjuu.promilia"),
            new Pkg("bili", "安卓B服", "com.manjuu.promilia.bilibili"),
            new Pkg("tw", "安卓台服", "com.jimi.azurpromilia"),
            new Pkg("jp", "安卓日服", "com.Yostar.AzurpromiliaJP")
    };

    // ---------------- 数据目录解析（Android 11+ 有多个等价挂载点） ----------------

    private static final java.util.Map<String, String> RES_CACHE = new java.util.HashMap<>();

    /** 返回该包名可用的 /files/.res 路径；找不到返回 null */
    public static String resDirOf(String pkg) {
        String cached = RES_CACHE.get(pkg);
        if (cached != null) return cached;
        String[] bases = new String[]{
                "/storage/emulated/0/Android/data/" + pkg,
                "/storage/self/primary/Android/data/" + pkg,
                "/mnt/pass_through/0/emulated/0/Android/data/" + pkg,
                "/mnt/runtime/default/emulated/0/Android/data/" + pkg,
                "/mnt/runtime/read/emulated/0/Android/data/" + pkg,
                "/data/media/0/Android/data/" + pkg
        };
        for (String b : bases) {
            try {
                String out = Shell.exec("ls '" + b + "/files/.res' 2>&1");
                if (out.contains("default_package") || out.contains("raw_streaming_package")) {
                    String r = b + "/files/.res";
                    RES_CACHE.put(pkg, r);
                    return r;
                }
            } catch (Throwable ignored) { }
        }
        return null;
    }

    /** 清掉缓存（换服/重连后重新探测） */
    public static void clearResCache() { RES_CACHE.clear(); }

    /** 多个候选根目录，逐个试（不同 ROM 挂载点可能不同） */
    public static String[] roots() {
        return new String[]{"/storage/emulated/0", "/sdcard", "/storage/self/primary"};
    }

    public static Pkg pkgById(String id) {
        for (Pkg p : PKGS) if (p.id.equals(id)) return p;
        return PKGS[0];
    }

    public static File resDir(String storage, Pkg p) {
        return new File(storage + "/Android/data/" + p.pkg + "/files/.res/default_package");
    }

    public static File bundleDir(String storage, Pkg p) { return new File(resDir(storage, p), "BundleFiles"); }

    public static File backupDir(String storage, Pkg p) {
        return new File(storage + "/反虚化备份/" + p.id);
    }

    // ---------------- 读写 ----------------
    static byte[] read(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n <= 0) break;
                off += n;
            }
            return b;
        }
    }

    static void write(File f, byte[] d) throws IOException {
        File p = f.getParentFile();
        if (p != null) p.mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(d);
            out.getFD().sync();
        }
    }

    public static String version(File res) {
        File m = new File(res, "ManifestFiles");
        File[] fs = m.listFiles();
        if (fs == null) return "未知";
        for (File f : fs) {
            String n = f.getName();
            if (!n.endsWith(".bytes")) continue;
            StringBuilder num = new StringBuilder();
            for (int i = 0; i < n.length(); i++) {
                char c = n.charAt(i);
                if (Character.isDigit(c)) num.append(c);
                else if (num.length() >= 6) break;
                else num.setLength(0);
            }
            if (num.length() >= 6) return num.toString();
        }
        return "未知";
    }

    /** 目标文件列表：给定名字里存在的那些 */
    public static List<File> targets(File bundleDir, List<String> names) {
        List<File> out = new ArrayList<>();
        for (String n : names) {
            File f = new File(bundleDir, n);
            if (f.isFile()) out.add(f);
        }
        return out;
    }

    public static List<File> targets(File bundleDir) {
        return targets(bundleDir, java.util.Arrays.asList(KNOWN));
    }
}