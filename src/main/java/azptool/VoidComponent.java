package azptool;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 虚化组件（脚本 PathID 5966084841064662984）的固定字段布局。
 * 对象总长 124 字节；偏移由 typetree 推导并用黄金样本核对过。
 * 若将来类定义变化（长度不是 124），工具会拒绝改这个对象而不是乱写。
 */
public final class VoidComponent {

    public static final long SCRIPT_PATH_ID = 5966084841064662984L;
    public static final int OBJECT_SIZE = 124;

    public static final int OFF_SCRIPT_FILEID = 16;
    public static final int OFF_SCRIPT_PATHID = 20;

    /** 字段 → 对象内偏移 */
    public static final Map<String, Integer> FIELDS = new LinkedHashMap<>();
    /** 字段 → 目标值（关掉虚化） */
    public static final Map<String, Float> TARGETS = new LinkedHashMap<>();

    static {
        FIELDS.put("void_distance", 60);
        FIELDS.put("hide_distance", 64);
        FIELDS.put("void_coefficient", 68);
        FIELDS.put("void_start_angle", 72);
        FIELDS.put("void_max_angle", 76);
        FIELDS.put("void_npc_distance", 80);
        FIELDS.put("void_npc_radius", 84);
        FIELDS.put("void_npc_angle", 88);
        FIELDS.put("voidNpcRadius", 92);
        FIELDS.put("void_start_angle_mount", 96);
        FIELDS.put("void_max_angle_mount", 100);

        TARGETS.put("void_distance", 0f);
        TARGETS.put("hide_distance", 0f);
        TARGETS.put("void_npc_distance", 0f);
        TARGETS.put("void_npc_radius", 0f);
        TARGETS.put("voidNpcRadius", 0f);
        TARGETS.put("void_coefficient", 0f);      // int，同样写 4 字节
        TARGETS.put("void_start_angle", -360f);
        TARGETS.put("void_npc_angle", -360f);
        TARGETS.put("void_start_angle_mount", -360f);
        TARGETS.put("void_max_angle", -361f);
        TARGETS.put("void_max_angle_mount", -361f);
    }

    /** int 型字段（按 int 写 0，字节上与 float 0.0 相同） */
    public static boolean isInt(String name) { return name.equals("void_coefficient"); }

    public static boolean looksLikeComponent(byte[] buf, int start, int size) {
        if (size != OBJECT_SIZE) return false;
        if (start + OBJECT_SIZE > buf.length) return false;
        return Util.le64(buf, start + OFF_SCRIPT_PATHID) == SCRIPT_PATH_ID;
    }

    public static float readFloat(byte[] buf, int start, String field) {
        return Float.intBitsToFloat(Util.le32(buf, start + FIELDS.get(field)));
    }

    /** 就地把目标值写进去，返回是否有改动 */
    public static boolean apply(byte[] buf, int start) {
        boolean changed = false;
        for (Map.Entry<String, Integer> e : FIELDS.entrySet()) {
            int off = start + e.getValue();
            float target = TARGETS.get(e.getKey());
            int bits = isInt(e.getKey()) ? (int) target : Float.floatToRawIntBits(target);
            if (Util.le32(buf, off) != bits) {
                Util.putLe32(buf, off, bits);
                changed = true;
            }
        }
        return changed;
    }
}
