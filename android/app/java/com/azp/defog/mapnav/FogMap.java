package com.azp.defog.mapnav;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * 迷雾位图：把整张大地图切成方格（默认 4 米一格），记录哪些格子已经「擦掉」。每天（游戏日）重置一次。
 *
 * 有两层，故意分开：
 *   · SEEN  真实覆盖：以角色坐标为圆心、半径 100 米的圆，角色走过的路径上累积。这是给「还剩哪里没扫过」「怪群里哪里还没看过」
 *           这类判断用的，圆心必须在角色身上，不然会把游戏其实没扫到的地方标成已扫；
 *   · SHOWN 显示用的雾：擦除的圆心落后于角色（见 FogTracker 的「沿路径滞后」），角色站在圆靠前的位置，
 *           这样走路时浮窗里角色前方还看得到没擦掉的雾。它始终是 SEEN 的子集（只会比真实覆盖保守，不会多报）。
 *
 * 纯 Java，无 Android 依赖；序列化用 Deflate（一张图 30 万格，擦掉一部分后压到几 KB）。
 */
public final class FogMap {

    public enum Layer { SEEN, SHOWN }

    public final MapCal cal;
    public final double cellMeters;
    /** 一格等于多少世界单位 */
    public final double cellUnits;
    /** 每边的格数 */
    public final int n;

    private final byte[] seen, shown;
    private long dayKey;
    private int seenCount, shownCount;

    public FogMap(MapCal cal, double cellMeters) {
        this.cal = cal; this.cellMeters = cellMeters;
        this.cellUnits = cellMeters * cal.unitsPerMeter;
        this.n = (int) Math.ceil(MapCal.WORLD_SPAN / cellUnits);
        this.seen = new byte[n * n];
        this.shown = new byte[n * n];
    }

    /** 游戏日的编号：按「每天 resetHour 点换日」算。tzOffsetMin 是本机时区相对 UTC 的分钟数（UTC+8 就是 480） */
    public static long dayKey(long epochMs, int tzOffsetMin, int resetHour) {
        long local = epochMs + tzOffsetMin * 60000L - resetHour * 3600000L;
        return Math.floorDiv(local, 86400000L);
    }

    public long dayKey() { return dayKey; }

    /** 换日：清空两层并记下新的日编号。返回是不是真的换了 */
    public boolean rollover(long newDayKey) {
        if (newDayKey == dayKey) return false;
        clear();
        dayKey = newDayKey;
        return true;
    }

    /** 只把迷雾记成新的一天，不清空（用户选了「保留」时用）。返回是不是真的换了 */
    public boolean adoptDay(long newDayKey) {
        if (newDayKey == dayKey) return false;
        dayKey = newDayKey;
        return true;
    }

    public void clear() {
        java.util.Arrays.fill(seen, (byte) 0);
        java.util.Arrays.fill(shown, (byte) 0);
        seenCount = shownCount = 0;
    }

    private byte[] arr(Layer l) { return l == Layer.SEEN ? seen : shown; }

    /** 世界坐标 → 格索引（可能越界，调用方自己判断） */
    public int cellX(double wx) { return (int) Math.floor((wx + MapCal.WORLD_HALF) / cellUnits); }

    public int cellY(double wy) { return (int) Math.floor((wy + MapCal.WORLD_HALF) / cellUnits); }

    public boolean erased(Layer l, double wx, double wy) {
        int i = cellX(wx), j = cellY(wy);
        return i >= 0 && j >= 0 && i < n && j < n && arr(l)[j * n + i] != 0;
    }

    /** 某格是否已擦（格索引，越界算没擦） */
    public boolean erasedCell(Layer l, int i, int j) {
        return i >= 0 && j >= 0 && i < n && j < n && arr(l)[j * n + i] != 0;
    }

    /** 擦掉一个圆（圆心 / 半径都是世界单位）：格子中心落在圆里就擦。返回新擦掉的格数 */
    public int eraseDisc(Layer l, double wx, double wy, double rUnits) {
        byte[] a = arr(l);
        double cxCell = (wx + MapCal.WORLD_HALF) / cellUnits, cyCell = (wy + MapCal.WORLD_HALF) / cellUnits;
        double rc = rUnits / cellUnits;
        int j0 = Math.max(0, (int) Math.ceil(cyCell - rc - 0.5)), j1 = Math.min(n - 1, (int) Math.floor(cyCell + rc - 0.5));
        int added = 0;
        for (int j = j0; j <= j1; j++) {
            double dy = (j + 0.5) - cyCell;
            double h2 = rc * rc - dy * dy;
            if (h2 < 0) continue;
            double h = Math.sqrt(h2);
            int i0 = Math.max(0, (int) Math.ceil(cxCell - h - 0.5)), i1 = Math.min(n - 1, (int) Math.floor(cxCell + h - 0.5));
            int row = j * n;
            for (int i = i0; i <= i1; i++) {
                if (a[row + i] == 0) { a[row + i] = 1; added++; }
            }
        }
        if (l == Layer.SEEN) seenCount += added; else shownCount += added;
        return added;
    }

    public int erasedCells(Layer l) { return l == Layer.SEEN ? seenCount : shownCount; }

    /** 已擦面积（平方米） */
    public double erasedAreaM2(Layer l) { return erasedCells(l) * cellMeters * cellMeters; }

    // ---- 序列化 ----

    private static final int MAGIC = 0x464F4731;   // "FOG1"

    public byte[] encode() throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(new DeflaterOutputStream(bo));
        d.writeInt(MAGIC);
        d.writeUTF(cal.id);
        d.writeInt(n);
        d.writeDouble(cellMeters);
        d.writeLong(dayKey);
        d.write(seen);
        d.write(shown);
        d.close();
        return bo.toByteArray();
    }

    /** 读回来；地图 id、格数、格子大小对不上（比如换了格子大小）就返回 null，调用方用新的空图 */
    public static FogMap decode(byte[] b, MapCal cal, double cellMeters) throws IOException {
        DataInputStream d = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(b)));
        if (d.readInt() != MAGIC) return null;
        String id = d.readUTF();
        int n = d.readInt();
        double cm = d.readDouble();
        long key = d.readLong();
        FogMap m = new FogMap(cal, cellMeters);
        if (!id.equals(cal.id) || n != m.n || Math.abs(cm - cellMeters) > 1e-9) return null;
        d.readFully(m.seen);
        d.readFully(m.shown);
        m.dayKey = key;
        for (byte v : m.seen) if (v != 0) m.seenCount++;
        for (byte v : m.shown) if (v != 0) m.shownCount++;
        return m;
    }
}
