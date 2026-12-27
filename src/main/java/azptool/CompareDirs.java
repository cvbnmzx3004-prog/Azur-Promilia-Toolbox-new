package azptool;

import java.nio.file.*;
import java.util.*;

public class CompareDirs {
    public static void main(String[] a) throws Exception {
        Path d1 = Paths.get(a[0]), d2 = Paths.get(a[1]);
        int files = 0, segs = 0, diff = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(d1)) {
            for (Path p : ds) {
                Path q = d2.resolve(p.getFileName());
                if (!Files.exists(q)) continue;
                files++;
                byte[] A = Files.readAllBytes(p), B = Files.readAllBytes(q);
                List<int[]> s1 = Segment.walk(A), s2 = Segment.walk(B);
                if (s1.size() != s2.size()) { System.out.println(p.getFileName() + " 段数不同"); continue; }
                int fdiff = 0;
                for (int i = 0; i < s1.size(); i++) {
                    byte[] pa = Segment.parse(A, s1.get(i)[0], s1.get(i)[1]).plain;
                    byte[] pb = Segment.parse(B, s2.get(i)[0], s2.get(i)[1]).plain;
                    segs++;
                    if (Arrays.equals(pa, pb)) continue;
                    int d = 0;
                    int n = Math.min(pa.length, pb.length);
                    for (int k = 0; k < n; k++) if (pa[k] != pb[k]) d++;
                    fdiff += d;
                }
                diff += fdiff;
                System.out.printf("%-32s 明文差异字节=%d%n", p.getFileName(), fdiff);
            }
        }
        System.out.println("合计：文件 " + files + " 段 " + segs + " 明文差异合计 " + diff);
    }
}
