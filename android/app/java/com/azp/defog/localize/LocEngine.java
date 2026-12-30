package com.azp.defog.localize;

import android.content.Context;
import android.content.pm.PackageManager;

import com.azp.defog.RunLog;
import com.azp.defog.Shell;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 简中化 / 汉化的执行层：把原生引擎和内置数据放到 /data/local/tmp，以 shell 身份运行。
 * 引擎源码在 native/loc/，按“原文内容”匹配译文，游戏更新后旧译文自动沿用。
 */
final class LocEngine {

    static final String DIR = "/storage/emulated/0/Download/AzurPromiliaLoc";
    private static final String TMP = "/data/local/tmp/azp_loc";
    private static final String BIN = TMP + "/azp_loc";
    /** AzurTextFinder 1.x 的备份目录：它写过的文件可以直接接管 */
    private static final String LEGACY = "/storage/emulated/0/Download/AzurTextFinder";

    enum Edition {
        TW("tw", "台服", "com.jimi.azurpromilia"),
        JP("jp", "日服", "com.Yostar.AzurpromiliaJP");

        final String id, label, pkg;
        Edition(String id, String label, String pkg) { this.id = id; this.label = label; this.pkg = pkg; }
        String res() { return resOf(pkg); }
        String backup() { return DIR + "/backup_" + id; }
    }

    private final Context ctx;
    private final Shell.Line log;

    LocEngine(Context c, Shell.Line log) {
        this.ctx = c.getApplicationContext();
        this.log = log;
    }

    static String resOf(String pkg) {
        return "/storage/emulated/0/Android/data/" + pkg + "/files/.res";
    }

    static boolean installed(Context c, String pkg) {
        try { c.getPackageManager().getPackageInfo(pkg, 0); return true; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    private static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    // ---------------- 准备 ----------------

    private void prepare() throws Exception {
        File ext = ctx.getExternalFilesDir(null);
        if (ext == null) throw new IOException("外部存储目录不可用");
        File stage = new File(ext, "loc");
        // 资产必须放在 assets 根目录：Windows 上 aapt2 会把嵌套目录的 ZIP 路径写成反斜杠，
        // Android AssetManager 按斜杠查找时找不到文件。
        String[][] files = {
                {"loc_azp_loc", "azp_loc"},
                {"loc_jp_pool_ops.bin", "jp/pool_ops.bin"},
                {"loc_jp_ui_seg.bin", "jp/ui_seg.bin"},
                {"loc_jp_patch_meta.txt", "jp/patch_meta.txt"},
                {"loc_patch_meta_tw.txt", "patch_meta_tw.txt"}
        };
        for (String[] f : files) copyAsset(f[0], new File(stage, f[1]));
        // 内置国服预设是可选的：把星原探测器生成的 preset_cn.tsv 放进 assets/ 再打包
        File builtin = new File(stage, "preset_cn.tsv");
        if (builtin.exists() && !builtin.delete()) throw new IOException("无法更新内置预设");
        try {
            copyAsset("loc_preset_cn.tsv", builtin);
        } catch (java.io.IOException e) {
            // 内置预设是可选项：只有资源不存在时忽略，目录/写入错误仍要报出来
            if (!(e.getCause() instanceof java.io.FileNotFoundException)) throw e;
        }

        sh("rm -rf " + TMP + " && mkdir -p " + TMP + " " + q(DIR)
                + " && cp -r " + q(stage.getAbsolutePath()) + "/. " + TMP + "/"
                + " && chmod 755 " + BIN);
    }

    private void copyAsset(String name, File dst) throws IOException {
        File dir = dst.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建目录 " + dir);
        try (InputStream in = ctx.getAssets().open(name); OutputStream out = new FileOutputStream(dst)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        } catch (java.io.FileNotFoundException e) {
            throw new IOException("安装包缺少资源 " + name + "，请安装完整 APK", e);
        }
    }

    private void sh(String cmd) throws Exception {
        String out = Shell.execX(cmd);
        if (Shell.lastExit != 0) throw new IOException("命令失败：" + out);
    }

    /** 运行引擎并解析结果 JSON；进度行实时回传 */
    private JSONObject run(String args) throws Exception {
        final StringBuilder json = new StringBuilder();
        final boolean[] inJson = {false};
        final String[] last = {""};
        int code = Shell.execLines(BIN + " " + args, new Shell.Line() {
            @Override public void line(String s) {
                if (s.equals("RESULT_JSON_BEGIN")) inJson[0] = true;
                else if (s.equals("RESULT_JSON_END")) inJson[0] = false;
                else if (inJson[0]) json.append(s);
                else {
                    last[0] = s;
                    if (s.startsWith("LOC_STEP ")) log.line(s.substring(9));
                    else if (s.startsWith("PROGRESS ")) log.line("扫描游戏文件 " + s.substring(9));
                }
            }
        });
        RunLog.i("loc", args + " → " + code + " " + json);
        if (json.length() == 0) throw new IOException("引擎异常退出（" + code + "）" + last[0]);
        try { return new JSONObject(json.toString()); }
        catch (JSONException e) { throw new IOException("引擎返回无法解析：" + json); }
    }

    private static final String OUT = TMP + "/result.json";

    // ---------------- 动作 ----------------

    JSONObject status(Edition e) throws Exception {
        prepare();
        return run("status " + q(e.res()) + " " + q(e.backup()) + " " + OUT + " --legacy-backup " + q(LEGACY));
    }

    /** 内置国服预设在前，导入的在后：后者覆盖前者 */
    private String cnPresetArgs() {
        return " --preset " + TMP + "/preset_cn.tsv --preset " + q(DIR + "/preset_cn.tsv");
    }

    private boolean exists(String path) throws Exception {
        Shell.execX("test -f " + q(path));
        return Shell.lastExit == 0;
    }

    JSONObject apply(Edition e, boolean compact) throws Exception {
        prepare();
        sh("am force-stop " + e.pkg);
        String opts = " --legacy-backup " + q(LEGACY) + (compact ? " --compact" : "")
                + " --custom " + q(DIR + "/custom_" + e.id + ".tsv")
                + " --report " + q(DIR + "/untranslated_" + e.id + ".tsv")
                + " --known " + TMP + (e == Edition.JP ? "/jp/patch_meta.txt" : "/patch_meta_tw.txt");
        if (e == Edition.JP) {
            // 内置的日服旧译文只适配一个版本：版本对得上时生成一次，之后一直作为补充
            String local = DIR + "/preset_jp_local.tsv";
            if (!exists(local)) {
                JSONObject r = run("learn " + q(e.res()) + " " + TMP + "/jp " + q(local) + " " + OUT
                        + " --backup " + q(e.backup()) + " --legacy-backup " + q(LEGACY));
                if (!r.optBoolean("ok")) log.line("内置旧译文对不上当前版本，只使用国服预设");
            }
            // 旧译文打底，国服官方译文优先
            opts += " --preset " + q(local);
        }
        opts += cnPresetArgs();
        return run("localize " + e.id + " " + q(e.res()) + " " + q(e.backup()) + " " + OUT + opts);
    }

    /** 导入星原探测器生成的预设 */
    void importPreset(File file) throws Exception {
        sh("mkdir -p " + q(DIR) + " && cp -f " + q(file.getAbsolutePath()) + " " + q(DIR + "/preset_cn.tsv"));
    }

    JSONObject restore(Edition e) throws Exception {
        prepare();
        sh("am force-stop " + e.pkg);
        return run("unlocalize " + q(e.res()) + " " + q(e.backup()) + " " + OUT + " --legacy-backup " + q(LEGACY));
    }
}
