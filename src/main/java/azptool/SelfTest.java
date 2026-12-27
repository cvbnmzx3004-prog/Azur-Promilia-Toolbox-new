package azptool;

import java.nio.file.*;
import java.util.*;

/** 自检：内置样本目录两两比对（供 CI 用，路径取自环境变量）。 */
public class SelfTest {
    public static void run() throws Exception {
        String o = System.getenv("AZP_ORIG");
        String p = System.getenv("AZP_PATCHED");
        if (o == null || p == null) { System.out.println("请设置 AZP_ORIG / AZP_PATCHED"); return; }
        CompareDirs.main(new String[]{o, p});
    }
}
