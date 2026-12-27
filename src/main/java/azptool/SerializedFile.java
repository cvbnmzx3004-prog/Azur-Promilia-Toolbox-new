package azptool;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 只解析到「对象表」——足够定位 MonoBehaviour。
 * 注意：头部 4 个字段是具体的大端，头之后的元数据按头里声明的 endianness（这类文件是小端）。
 */
public final class SerializedFile {

    public static final class Obj {
        public long pathId, start;
        public int size, typeId;
    }

    public int version;
    public long dataOffset;
    public boolean little;
    public int[] classIds;
    public List<Obj> objects = new ArrayList<>();
    public byte[] data;
    private int p;

    private int u32(int pos) { return little ? Util.le32(data, pos) : Util.be32(data, pos); }
    private long u64(int pos) { return little ? Util.le64(data, pos) : Util.be64(data, pos); }

    public static SerializedFile parse(byte[] buf) {
        SerializedFile s = new SerializedFile();
        s.data = buf;
        if (buf.length < 48) throw new IllegalStateException("SerializedFile 太短");
        s.version = Util.be32(buf, 8);
        s.little = buf[16] == 0;
        if (s.version < 22) throw new IllegalStateException("只支持 22+，当前 " + s.version);
        s.dataOffset = Util.be64(buf, 32);
        s.p = 48;

        while (s.p < buf.length && buf[s.p] != 0) s.p++;
        s.p++;
        s.p += 4; // target platform
        s.p += 1; // enable_type_tree

        int typeCount = s.u32(s.p); s.p += 4;
        s.classIds = new int[typeCount];
        for (int t = 0; t < typeCount; t++) {
            s.classIds[t] = s.u32(s.p); s.p += 4;
            s.p += 1;                       // isStripped
            s.p += 2;                       // scriptTypeIndex
            if (s.classIds[t] == 114) s.p += 16;
            s.p += 16;                      // oldTypeHash
            int nodeCount = s.u32(s.p);
            int strSize = s.u32(s.p + 4);
            s.p += 8 + nodeCount * 32 + strSize;
            int depCount = s.u32(s.p); s.p += 4 + depCount * 4;
        }

        int objCount = s.u32(s.p); s.p += 4;
        for (int i = 0; i < objCount; i++) {
            s.p = (s.p + 3) & ~3;
            Obj o = new Obj();
            o.pathId = s.u64(s.p); s.p += 8;
            o.start = s.u64(s.p) + s.dataOffset; s.p += 8;
            o.size = s.u32(s.p); s.p += 4;
            o.typeId = s.u32(s.p); s.p += 4;
            if (o.start >= 0 && o.start + o.size <= buf.length) s.objects.add(o);
        }
        return s;
    }

    public int classOf(Obj o) {
        if (o.typeId < 0 || o.typeId >= classIds.length) return -1;
        return classIds[o.typeId];
    }

    public static String readString(byte[] buf, int pos) {
        int e = pos;
        while (e < buf.length && buf[e] != 0) e++;
        return new String(buf, pos, e - pos, StandardCharsets.UTF_8);
    }
}
