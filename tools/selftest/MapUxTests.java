import com.azp.defog.mapnav.DayRoll;
import com.azp.defog.mapnav.FogFiles;
import com.azp.defog.mapnav.FogMap;
import com.azp.defog.mapnav.MapCal;
import com.azp.defog.mapnav.ViewXform;

import java.io.File;

/**
 * 迷雾设置（开关 / 换日怎么办 / 手动重置）、全屏地图取景的自检（纯 Java）。
 * 画到屏幕上的部分（FullMapView）在 Android 端，这里测的是它们背后的「算」。
 */
public class MapUxTests {

    static void check(boolean ok, String what) { SelfTest.check(ok, what); }
    static void section(String s) { SelfTest.section(s); }

    static boolean near(double a, double b, double eps) { return Math.abs(a - b) <= eps; }

    public static void run() throws Exception {
        dayRoll();
        fogFiles();
        view();
    }

    // ------------------------------------------------------------ 换日

    static void dayRoll() {
        section("迷雾：换日时怎么办（自动换新 / 保留 / 问我）");
        long none = Long.MIN_VALUE;
        check(DayRoll.decide(DayRoll.AUTO, 5, 5, none) == DayRoll.Act.NONE, "同一天：什么都不做");
        check(DayRoll.decide(DayRoll.KEEP, 5, 5, none) == DayRoll.Act.NONE && DayRoll.decide(DayRoll.ASK, 5, 5, none) == DayRoll.Act.NONE, "同一天：保留 / 问我也什么都不做");
        check(DayRoll.decide(DayRoll.AUTO, 5, 6, none) == DayRoll.Act.CLEAR, "自动换新：换日就清空");
        check(DayRoll.decide(DayRoll.KEEP, 5, 6, none) == DayRoll.Act.ADOPT, "保留：换日不清空，只记新的一天");
        check(DayRoll.decide(DayRoll.ASK, 5, 6, none) == DayRoll.Act.PENDING, "问我：第一次发现换日，先等用户选");
        check(DayRoll.decide(DayRoll.ASK, 5, 6, 6) == DayRoll.Act.NONE, "问我：同一天不重复问");
        check(DayRoll.decide(DayRoll.ASK, 5, 7, 6) == DayRoll.Act.PENDING, "问我：又过了一天再问（更新要问的日子）");
        check(DayRoll.sanitize(-1) == DayRoll.AUTO && DayRoll.sanitize(9) == DayRoll.AUTO && DayRoll.sanitize(2) == DayRoll.ASK, "存档里的选项越界当自动换新");

        FogMap f = new FogMap(MapCal.XINAYA, 4.0);
        f.rollover(10);
        f.eraseDisc(FogMap.Layer.SEEN, 0, 0, 500);
        f.eraseDisc(FogMap.Layer.SHOWN, 0, 0, 500);
        int cells = f.erasedCells(FogMap.Layer.SEEN);
        check(cells > 0 && f.adoptDay(11) && f.dayKey() == 11 && f.erasedCells(FogMap.Layer.SEEN) == cells, "adoptDay：记成新的一天，已擦的格子一个不少");
        check(!f.adoptDay(11), "adoptDay：已经是这一天返回 false");
        check(f.rollover(12) && f.erasedCells(FogMap.Layer.SEEN) == 0 && f.erasedCells(FogMap.Layer.SHOWN) == 0 && f.dayKey() == 12, "rollover：换日清空两层");
    }

    static void fogFiles() throws Exception {
        section("迷雾存档：不是今天的存档，按用户选择保留或清空");
        File dir = File.createTempFile("azfog", "");
        dir.delete();
        dir.mkdirs();
        try {
            FogMap f = FogFiles.loadOrNew(dir, MapCal.FULISI, 4.0, 100);
            check(f.dayKey() == 100 && f.erasedCells(FogMap.Layer.SEEN) == 0, "没有存档：新的空图，记成今天");
            f.eraseDisc(FogMap.Layer.SEEN, 100, 100, 800);
            int n = f.erasedCells(FogMap.Layer.SEEN);
            FogFiles.save(dir, f);
            FogMap same = FogFiles.loadOrNew(dir, MapCal.FULISI, 4.0, 100, true);
            check(same.erasedCells(FogMap.Layer.SEEN) == n && same.dayKey() == 100, "同一天读回来：原样");
            FogMap clr = FogFiles.loadOrNew(dir, MapCal.FULISI, 4.0, 101, true);
            check(clr.erasedCells(FogMap.Layer.SEEN) == 0 && clr.dayKey() == 101, "隔天 + 自动换新：清空");
            FogMap keep = FogFiles.loadOrNew(dir, MapCal.FULISI, 4.0, 101, false);
            check(keep.erasedCells(FogMap.Layer.SEEN) == n && keep.dayKey() == 100, "隔天 + 不自动清空：原样读回，日子还是旧的（交给 DayRoll 决定）");
            FogMap old = FogFiles.loadOrNew(dir, MapCal.FULISI, 4.0, 101);
            check(old.erasedCells(FogMap.Layer.SEEN) == 0, "旧的 4 参数入口行为不变（隔天清空）");
            File other = FogFiles.file(dir, MapCal.XINAYA);
            check(!other.exists() && FogFiles.loadOrNew(dir, MapCal.XINAYA, 4.0, 55, false).dayKey() == 55, "别的地图没有存档：新图记成今天");
        } finally {
            File[] fs = dir.listFiles();
            if (fs != null) for (File x : fs) x.delete();
            dir.delete();
        }
    }

    // ------------------------------------------------------------ 取景

    static void view() {
        section("全屏地图取景：拖动 / 缩放 / 范围");
        ViewXform v = new ViewXform();
        v.setSize(2400, 1080);
        check(near(v.minUpp, 16384 * 1.04 / 1080, 1e-9) && v.maxUpp == ViewXform.MAX_ZOOM_UPP, "缩放范围：最小 = 整张图塞进短边，最大 = 2 世界单位每像素");
        v.fitAll();
        check(v.cx == 0 && v.cy == 0 && near(v.upp, v.minUpp, 1e-9), "看全图");
        check(near(v.sx(0), 1200, 1e-9) && near(v.sy(0), 540, 1e-9), "世界中心在屏幕中心");
        check(near(v.wx(v.sx(1234.5)), 1234.5, 1e-9) && near(v.wy(v.sy(-777)), -777, 1e-9), "世界 ↔ 屏幕互逆");

        v.fitSpan(1000, -2000, 8000);
        check(near(v.upp, 8000.0 / 1080, 1e-9) && v.cx == 1000 && v.cy == -2000, "看一块：8000 世界单位塞进短边");
        double wxBefore = v.wx(600), wyBefore = v.wy(300);
        v.zoomAt(600, 300, 2);
        check(near(v.wx(600), wxBefore, 1e-6) && near(v.wy(300), wyBefore, 1e-6), "以手指为中心放大：手指下面的点不动");
        check(near(v.upp, 8000.0 / 1080 / 2, 1e-9), "放大 2 倍：每像素的世界单位减半");
        v.zoomAt(100, 100, 0.5);
        check(near(v.wx(100), wxBefore, 1e-6) || v.upp <= v.minUpp, "缩小后手指下的点仍不动（除非到边）");
        for (int i = 0; i < 40; i++) v.zoomAt(1200, 540, 1.5);
        check(near(v.upp, v.maxUpp, 1e-9), "放大封顶");
        for (int i = 0; i < 40; i++) v.zoomAt(1200, 540, 0.5);
        check(near(v.upp, v.minUpp, 1e-9), "缩小封底（整张图）");

        v.fitSpan(0, 0, 4000);
        double cx0 = v.cx;
        v.panBy(100, 0);
        check(near(v.cx, cx0 - 100 * v.upp, 1e-9), "手指往右拖：地图跟着往右，中心往左");
        v.panBy(-1e9, -1e9);
        check(v.cx <= MapCal.WORLD_HALF && v.cy <= MapCal.WORLD_HALF && v.cx >= -MapCal.WORLD_HALF, "拖得再远，中心也不会离开世界范围");
        v.setSize(1280, 720);
        check(near(v.minUpp, 16384 * 1.04 / 720, 1e-9), "换屏幕尺寸后重算范围");
        check(v.near(v.wx(500), v.wy(300), 503, 304, 6) && !v.near(v.wx(500), v.wy(300), 520, 300, 6), "点中判定：像素半径内才算");
    }
}
