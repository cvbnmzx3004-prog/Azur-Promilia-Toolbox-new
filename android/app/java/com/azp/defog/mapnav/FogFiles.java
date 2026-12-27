package com.azp.defog.mapnav;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * 迷雾位图的落盘：一张地图一个文件（App 私有目录下，纯本地，不上传）。目录由调用方给
 * （Android 端传 context.getFilesDir() 下的子目录），这个类不依赖 Android。
 * 读回来如果不是今天的（日编号对不上）就当没有，返回一张新的空图——每天重置就是这么实现的。
 */
public final class FogFiles {

    private FogFiles() { }

    public static File file(File dir, MapCal cal) {
        return new File(dir, "fog_" + cal.id + ".bin");
    }

    /** 先写临时文件再改名，写到一半断电不会留下半个文件 */
    public static void save(File dir, FogMap m) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("建不了目录 " + dir);
        File f = file(dir, m.cal), tmp = new File(dir, f.getName() + ".tmp");
        FileOutputStream o = new FileOutputStream(tmp);
        try { o.write(m.encode()); } finally { o.close(); }
        if (!tmp.renameTo(f)) {
            if (f.exists() && !f.delete()) throw new IOException("覆盖不了 " + f);
            if (!tmp.renameTo(f)) throw new IOException("改名失败 " + f);
        }
    }

    /** 读今天的迷雾；没有 / 损坏 / 不是今天 / 格子大小变了，都返回新的空图（已记好 dayKey） */
    public static FogMap loadOrNew(File dir, MapCal cal, double cellMeters, long dayKey) {
        return loadOrNew(dir, cal, cellMeters, dayKey, true);
    }

    /**
     * clearStale = false：存档不是今天的也原样保留（dayKey 还是存档里的旧日子），由调用方按用户的选择决定换不换新
     * （见 DayRoll）。没有存档 / 损坏 / 格子大小变了仍然返回新的空图，记成今天。
     */
    public static FogMap loadOrNew(File dir, MapCal cal, double cellMeters, long dayKey, boolean clearStale) {
        FogMap m = null;
        File f = file(dir, cal);
        if (f.isFile()) {
            try {
                FileInputStream in = new FileInputStream(f);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int k;
                while ((k = in.read(buf)) > 0) bo.write(buf, 0, k);
                in.close();
                m = FogMap.decode(bo.toByteArray(), cal, cellMeters);
            } catch (Throwable ignored) { m = null; }
        }
        if (m == null) {
            m = new FogMap(cal, cellMeters);
            m.rollover(dayKey);
        } else if (clearStale) {
            m.rollover(dayKey);   // 不是今天的就清空；是今天的 rollover 返回 false，保留
        }
        return m;
    }
}
