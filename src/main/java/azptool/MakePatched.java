package azptool;

import java.nio.file.*;
import java.util.*;

/** 把 src 目录里的 .r 打补丁后写到 dst（不改源文件），用于校验。 */
public class MakePatched {
    public static void main(String[] a) throws Exception {
        Path src = Paths.get(a[0]), dst = Paths.get(a[1]);
        Files.createDirectories(dst);
        List<Path> list = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(src)) {
            for (Path p : ds) if (p.toString().endsWith(".r")) list.add(p);
        }
        Collections.sort(list);
        int n = 0, comps = 0, bad = 0;
        for (Path p : list) {
            byte[] d = Files.readAllBytes(p);
            Engine.FileResult r = Engine.patch(d, p.getFileName().toString());
            if (r.components == 0) continue;
            Files.write(dst.resolve(p.getFileName()), r.patched);
            n++; comps += r.components;
            if (!r.sizeOk || !r.crcOk) bad++;
            System.out.println(p.getFileName() + " 组件=" + r.components + " 长度=" + r.sizeOk + " CRC=" + r.crcOk);
        }
        System.out.println("文件 " + n + " 组件 " + comps + " 异常 " + bad);
    }
}
