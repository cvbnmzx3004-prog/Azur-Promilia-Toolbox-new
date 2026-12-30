package com.azp.defog;

import android.content.pm.PackageManager;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 以 shell 身份执行命令：Shizuku（无 root）→ su（root）→ 普通 sh。
 * Shizuku 走 IShizukuService.newProcess（api 13 没有 Shizuku.newProcess，得直接拿 binder）。
 */
public final class Shell {

    public enum Mode { SHIZUKU, ROOT, APP }

    public static Mode mode = Mode.APP;
    public static String detail = "未检测";

    private Shell() { }

    /** binder 是否真的拿到了（getBinder 非空） */
    public static boolean hasBinder() {
        try {
            Object b = Class.forName("rikka.shizuku.Shizuku").getMethod("getBinder").invoke(null);
            return b != null;
        } catch (Throwable t) { return false; }
    }

    /** 注册 binder 到达回调（Shizuku 后启动时也能自动感知） */
    public static void listenBinder() {
        try {
            final Class<?> sz = Class.forName("rikka.shizuku.Shizuku");
            Class<?> iface = Class.forName("rikka.shizuku.Shizuku$OnBinderReceivedListener");
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    iface.getClassLoader(), new Class<?>[]{iface},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
                            detect();
                            return null;
                        }
                    });
            sz.getMethod("addBinderReceivedListener", iface).invoke(null, proxy);
        } catch (Throwable ignored) { }
    }

    public static boolean shizukuBinder() {
        try {
            Class<?> c = Class.forName("rikka.shizuku.Shizuku");
            return (Boolean) c.getMethod("pingBinder").invoke(null);
        } catch (Throwable t) { return false; }
    }

    public static boolean shizukuPermitted() {
        try {
            Class<?> c = Class.forName("rikka.shizuku.Shizuku");
            if (!(Boolean) c.getMethod("pingBinder").invoke(null)) return false;
            int r = (Integer) c.getMethod("checkSelfPermission").invoke(null);
            return r == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) { return false; }
    }

    public static void requestShizuku() {
        try {
            Class<?> c = Class.forName("rikka.shizuku.Shizuku");
            c.getMethod("requestPermission", int.class).invoke(null, 9001);
        } catch (Throwable ignored) { }
    }

    public static boolean rootAvailable() {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
            String out = readAll(p.getInputStream());
            p.waitFor();
            return out.contains("uid=0");
        } catch (Throwable t) { return false; }
    }

    public static void detect() {
        if (shizukuPermitted()) { mode = Mode.SHIZUKU; detail = "Shizuku 已授权"; return; }
        if (shizukuBinder()) { mode = Mode.APP; detail = "Shizuku 在运行，但本工具还没授权"; return; }
        if (rootAvailable()) { mode = Mode.ROOT; detail = "root 可用"; return; }
        mode = Mode.APP;
        detail = "没有 Shizuku 也没有 root";
    }

    /** 上一次 execX 的退出码（-1 表示没拿到） */
    public static int lastExit = -1;

    /** Shizuku 连接断开：需要用户回首页重新授权（不是普通的命令失败） */
    public static final class Broken extends Exception {
        public Broken(String m) { super(m); }
    }

    /** Shizuku 的 binder 现在还活着吗（root / 普通模式恒为 true） */
    public static boolean alive() {
        if (mode != Mode.SHIZUKU) return true;
        try {
            Object b = Class.forName("rikka.shizuku.Shizuku").getMethod("getBinder").invoke(null);
            return b instanceof android.os.IBinder && ((android.os.IBinder) b).pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 长时间操作前调用：Shizuku 断了就重新探测一次（可能是短暂重启），
     * 仍然连不上就抛 Broken，调用方据此提示「回首页重新授权」而不是抛 NPE。
     */
    public static void requireAlive() throws Broken {
        if (mode != Mode.SHIZUKU) return;
        if (alive()) return;
        detect();                                   // 试着重新探测一次
        if (mode == Mode.SHIZUKU && alive()) return;
        throw new Broken("Shizuku 连接已断开（binder 已失效）");
    }

    /** 拿到可用的 IShizukuService；拿不到就抛 Broken，绝不返回 null */
    private static moe.shizuku.server.IShizukuService shizuku() throws Broken {
        android.os.IBinder b;
        try {
            Object o = Class.forName("rikka.shizuku.Shizuku").getMethod("getBinder").invoke(null);
            if (!(o instanceof android.os.IBinder)) throw new Broken("Shizuku 连接已断开（binder 为空）");
            b = (android.os.IBinder) o;
        } catch (Broken e) {
            throw e;
        } catch (Throwable t) {
            throw new Broken("Shizuku 连接已断开：" + t);
        }
        if (!b.pingBinder()) throw new Broken("Shizuku 连接已断开（binder 已失效）");
        moe.shizuku.server.IShizukuService svc = moe.shizuku.server.IShizukuService.Stub.asInterface(b);
        if (svc == null) throw new Broken("Shizuku 服务不可用（binder 已死）");
        return svc;
    }

    /** 执行命令并带回退出码；错误信息不会被吞掉 */
    public static String execX(String cmd) throws Exception {
        String out;
        // 命令尾部可能自带 ';'，再拼 '; echo' 会变成 ';;' → sh: syntax error
        String c = cmd.trim();
        while (c.endsWith(";") || c.endsWith("&")) c = c.substring(0, c.length() - 1).trim();
        try {
            out = execRaw(c + "; echo __AZP_EXIT__$?");
        } catch (Exception e) {
            RunLog.i("shell", "execX 失败: " + shorten(cmd) + " → " + e);
            throw e;
        }
        int i = out.lastIndexOf("__AZP_EXIT__");
        if (i >= 0) {
            String code = out.substring(i + "__AZP_EXIT__".length()).trim();
            try { lastExit = Integer.parseInt(code.replaceAll("[^0-9-]", "")); }
            catch (Exception e) { lastExit = -1; }
            out = out.substring(0, i);
        } else {
            lastExit = -1;
        }
        RunLog.i("shell", "cmd=" + shorten(cmd) + "  exit=" + lastExit + "  out=" + shorten(out));
        return out;
    }

    private static String shorten(String s) {
        s = s.replace("\n", " | ");
        return s.length() > 400 ? s.substring(0, 400) + "…" : s;
    }

    /** 执行 shell 命令，返回合并输出（同时写运行日志） */
    public static String exec(String cmd) throws Exception {
        String out;
        try {
            out = execRaw(cmd);
        } catch (Exception e) {
            RunLog.i("shell", "命令失败: " + cmd + " → " + e);
            throw e;
        }
        String shortCmd = cmd.length() > 200 ? cmd.substring(0, 200) + "…" : cmd;
        String shortOut = out.length() > 600 ? out.substring(0, 600) + "…" : out;
        RunLog.i("shell", shortCmd.replace("\n", " ") + " → " + shortOut.replace("\n", " | "));
        return out;
    }

    /** 逐行回调的输出接收器 */
    public interface Line { void line(String s); }

    /** 长任务用：stdout/stderr 合并后逐行回传，返回退出码。在后台线程调用。 */
    public static int execLines(String cmd, Line cb) throws Exception {
        String full = "(" + cmd + ") 2>&1";
        if (mode == Mode.SHIZUKU) {
            requireAlive();
            moe.shizuku.server.IRemoteProcess rp = shizuku().newProcess(new String[]{"sh", "-c", full}, null, null);
            ParcelFileDescriptor pfd = rp.getInputStream();
            try { pump(new FileInputStream(pfd.getFileDescriptor()), cb); }
            finally { pfd.close(); }
            return rp.waitFor();
        }
        Process p = (mode == Mode.ROOT)
                ? Runtime.getRuntime().exec(new String[]{"su", "-c", full})
                : Runtime.getRuntime().exec(new String[]{"sh", "-c", full});
        pump(p.getInputStream(), cb);
        return p.waitFor();
    }

    private static void pump(InputStream in, Line cb) throws IOException {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(in, "UTF-8"))) {
            String s;
            while ((s = r.readLine()) != null) cb.line(s);
        }
    }

    private static String execRaw(String cmd) throws Exception {
        if (mode == Mode.SHIZUKU) {
            requireAlive();
            return shizukuExec(cmd);
        }
        final Process p = (mode == Mode.ROOT)
                ? Runtime.getRuntime().exec(new String[]{"su", "-c", cmd})
                : Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
        // stdout / stderr 必须并行读，否则一边写满管道会互相等死
        final StringBuilder ob = new StringBuilder(), eb = new StringBuilder();
        Thread t1 = new Thread(new Runnable() {
            public void run() { ob.append(readAll(p.getInputStream())); }
        });
        Thread t2 = new Thread(new Runnable() {
            public void run() { eb.append(readAll(p.getErrorStream())); }
        });
        t1.start(); t2.start();
        p.waitFor();
        t1.join(2000); t2.join(2000);
        return (ob.toString() + eb.toString()).trim();
    }

    /** 二进制命令的结果：stdout 原始字节 + stderr 文本 + 退出码（-1 表示没拿到） */
    public static final class Bin {
        public byte[] out = new byte[0];
        /** out 里有效的字节数。execBinary(cmd) 返回的数组刚好这么长；noCopy 模式下 out 可能比它长 */
        public int len = 0;
        public String err = "";
        public int exit = -1;
    }

    /** 能直接拿到内部缓冲区的输出流：大块输出（原始截图约 10 MB）省掉最后那一次整块复制 */
    private static final class Buf extends ByteArrayOutputStream {
        Buf(int cap) { super(Math.max(1024, cap)); }
        byte[] raw() { return buf; }
        int size2() { return count; }
    }

    private static final String EXIT_TAG = "__AZP_EXIT__";

    /**
     * 以当前身份（Shizuku / root / 普通）执行命令，并原样取回 stdout 的字节（截图 PNG 用）。
     * 不走文本通道，二进制不会被破坏；stderr 单独读，退出码从 stderr 末尾的标记里解出。
     * 不写运行日志（取帧每几秒一次，写日志会刷屏），失败原因由调用方记录。
     */
    public static Bin execBinary(String cmd) throws Exception {
        return execBinary(cmd, 1 << 20, false);
    }

    /**
     * @param sizeHint 预计的输出大小，缓冲区一次开够，避免 1MB→2MB→4MB…反复扩容复制
     * @param noCopy   true：r.out 直接是内部缓冲区（长度 ≥ r.len，只有前 r.len 字节有效），不再复制一份
     */
    public static Bin execBinary(String cmd, int sizeHint, boolean noCopy) throws Exception {
        String c = cmd.trim();
        while (c.endsWith(";") || c.endsWith("&")) c = c.substring(0, c.length() - 1).trim();
        String full = c + "; echo " + EXIT_TAG + "$? 1>&2";
        final Bin r = new Bin();
        String err;
        if (mode == Mode.SHIZUKU) {
            requireAlive();
            moe.shizuku.server.IShizukuService svc = shizuku();
            moe.shizuku.server.IRemoteProcess rp =
                    svc.newProcess(new String[]{"sh", "-c", full}, null, null);
            Buf ob = readFdBuf(rp.getInputStream(), sizeHint);      // stdout 先读完；stderr 只有一行标记，不会写满管道
            r.out = noCopy ? ob.raw() : ob.toByteArray();
            r.len = noCopy ? ob.size2() : r.out.length;
            err = new String(readFdBuf(rp.getErrorStream(), 256).toByteArray(), "UTF-8");
            rp.waitFor();
        } else {
            final Process p = (mode == Mode.ROOT)
                    ? Runtime.getRuntime().exec(new String[]{"su", "-c", full})
                    : Runtime.getRuntime().exec(new String[]{"sh", "-c", full});
            final Buf[] ob = new Buf[1];
            final byte[][] eb = new byte[1][];
            final int hint = sizeHint;
            Thread t1 = new Thread(new Runnable() {
                public void run() { ob[0] = readStreamBuf(p.getInputStream(), hint); }
            });
            Thread t2 = new Thread(new Runnable() {
                public void run() { eb[0] = readAllBytes(p.getErrorStream()); }
            });
            t1.start(); t2.start();
            p.waitFor();
            t1.join(5000); t2.join(2000);
            if (ob[0] != null) {
                r.out = noCopy ? ob[0].raw() : ob[0].toByteArray();
                r.len = noCopy ? ob[0].size2() : r.out.length;
            }
            err = eb[0] != null ? new String(eb[0], "UTF-8") : "";
        }
        int i = err.lastIndexOf(EXIT_TAG);
        if (i >= 0) {
            String code = err.substring(i + EXIT_TAG.length()).trim();
            try { r.exit = Integer.parseInt(code.replaceAll("[^0-9-]", "")); }
            catch (Exception e) { r.exit = -1; }
            err = err.substring(0, i);
        }
        r.err = err.trim();
        return r;
    }

    private static Buf readFdBuf(ParcelFileDescriptor pfd, int sizeHint) {
        Buf bos = new Buf(sizeHint);
        if (pfd == null) return bos;
        try (FileInputStream in = new FileInputStream(pfd.getFileDescriptor())) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        } catch (IOException ignored) { }
        try { pfd.close(); } catch (IOException ignored) { }
        return bos;
    }

    private static Buf readStreamBuf(InputStream in, int sizeHint) {
        Buf bos = new Buf(sizeHint);
        byte[] buf = new byte[65536];
        try { int n; while ((n = in.read(buf)) > 0) bos.write(buf, 0, n); } catch (IOException ignored) { }
        return bos;
    }

    private static byte[] readAllBytes(InputStream in) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 20);
        byte[] buf = new byte[65536];
        try { int n; while ((n = in.read(buf)) > 0) bos.write(buf, 0, n); } catch (IOException ignored) { }
        return bos.toByteArray();
    }

    private static String shizukuExec(String cmd) throws Exception {
        moe.shizuku.server.IShizukuService svc = shizuku();
        moe.shizuku.server.IRemoteProcess rp =
                svc.newProcess(new String[]{"sh", "-c", cmd}, null, null);
        String out = readFd(rp.getInputStream());
        String err = readFd(rp.getErrorStream());
        rp.waitFor();
        return (out + err).trim();
    }

    private static String readFd(ParcelFileDescriptor pfd) {
        if (pfd == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (FileInputStream in = new FileInputStream(pfd.getFileDescriptor())) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        } catch (IOException ignored) { }
        try { pfd.close(); } catch (IOException ignored) { }
        return new String(bos.toByteArray());
    }

    private static String readAll(InputStream in) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try { int n; while ((n = in.read(buf)) > 0) bos.write(buf, 0, n); } catch (IOException ignored) { }
        return new String(bos.toByteArray());
    }
}