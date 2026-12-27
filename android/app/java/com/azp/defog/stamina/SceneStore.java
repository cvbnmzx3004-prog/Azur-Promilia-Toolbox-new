package com.azp.defog.stamina;

import android.content.Context;

import com.azp.defog.vision.Frame;
import com.azp.defog.vision.SceneBank;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 界面库的存取（Android 这一侧）：内置样本在 assets/scenes/default.txt，用户在手机上录的存在
 * files/scenes/mine.txt。录制入口在体力助手页面（「录制界面」一栏）。
 *
 * 取帧服务和体力助手页面在同一个进程里，用的是同一个 SceneBank：页面录一张，监测马上就能用到。
 */
public final class SceneStore {

    private SceneStore() { }

    /** id、名字、是否反例（"-"）。id 要和 StaminaFlow / assets 里的默认界面库一致 */
    public static final String[][] SCENES = {
            {StaminaFlow.ENTRY, "委托主界面", "+"},
            {StaminaFlow.FORM, "编队界面", "+"},
            {StaminaFlow.RESULT, "结算界面", "+"},
            {StaminaFlow.BATTLE, "战斗界面", "+"},
            {SceneBank.OTHER, "其他界面", "-"},
    };

    private static SceneBank bank;

    public static synchronized SceneBank bank(Context c) {
        if (bank == null) {
            SceneBank b = new SceneBank();
            for (String[] s : SCENES) b.declare(s[0], s[1], "-".equals(s[2]));
            Context app = c.getApplicationContext();
            b.load(readAsset(app, "scenes/default.txt"), true);
            b.load(readFile(file(app)), false);
            bank = b;
        }
        return bank;
    }

    private static File file(Context app) {
        return new File(new File(app.getFilesDir(), "scenes"), "mine.txt");
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static String readAsset(Context app, String name) {
        try {
            InputStream in = app.getAssets().open(name);
            try {
                return readAll(in);
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return null;
        }
    }

    private static String readFile(File f) {
        if (!f.isFile()) return null;
        try {
            InputStream in = new FileInputStream(f);
            try {
                return readAll(in);
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return null;
        }
    }

    /** 把「我录的」写盘（先写临时文件再改名，中途被杀也不会留下半个文件） */
    public static synchronized void save(Context c) {
        Context app = c.getApplicationContext();
        File f = file(app);
        File tmp = new File(f.getParentFile(), "mine.tmp");
        try {
            f.getParentFile().mkdirs();
            String text = bank(app).serialize(true);
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(text.getBytes("UTF-8"));
            } finally {
                out.close();
            }
            if (!tmp.renameTo(f)) {
                f.delete();
                tmp.renameTo(f);
            }
        } catch (IOException e) {
            FrameDebug.fail(app, "界面库", "保存失败：" + e);
        }
    }

    /** 录一张当前画面（small 是整屏缩略图）；返回给用户看的一句话 */
    public static synchronized String record(Context c, String id, Frame small) {
        SceneBank b = bank(c);
        b.record(id, small, System.currentTimeMillis() / 1000);
        save(c);
        return b.nameOf(id) + "：已录 " + b.mineCount(id) + " 张";
    }

    public static synchronized void clear(Context c, String id) {
        bank(c).clearMine(id);
        save(c);
    }

    public static synchronized void clearAll(Context c) {
        bank(c).clearAllMine();
        save(c);
    }
}
