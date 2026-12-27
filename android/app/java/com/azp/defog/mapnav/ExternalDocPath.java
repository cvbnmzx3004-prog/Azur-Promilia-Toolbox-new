package com.azp.defog.mapnav;

/**
 * 文件管理器（系统文件选择器）返回的 content:// 链接 → 真实文件路径。
 * 工具已经有「所有文件访问」权限，能直接用 java.io.File 读，比 ContentResolver 逐个打开文件快得多
 * （星图项目的底图有 800 多个瓦片文件，几百 MB）。
 * 只认两种系统提供方：
 *   · 内部存储 / 存储卡（com.android.externalstorage.documents），文档 ID 形如 primary:Download/x.zip、1234-ABCD:Pkg
 *   · 下载（com.android.providers.downloads.documents），文档 ID 形如 raw:/storage/emulated/0/Download/x.zip
 * 其它提供方（云盘、微信、MediaStore 数字 ID……）返回 null，由调用方退回别的读法。纯 Java。
 */
public final class ExternalDocPath {

    private ExternalDocPath() { }

    public static final String EXTERNAL = "com.android.externalstorage.documents";
    public static final String DOWNLOADS = "com.android.providers.downloads.documents";

    /**
     * @param authority   content:// 链接的 authority
     * @param docId       DocumentsContract.getDocumentId / getTreeDocumentId 的结果
     * @param primaryRoot 主存储根目录（Environment.getExternalStorageDirectory，通常 /storage/emulated/0）
     * @return 真实路径；认不出返回 null
     */
    public static String toPath(String authority, String docId, String primaryRoot) {
        if (authority == null || docId == null || docId.isEmpty()) return null;
        if (DOWNLOADS.equals(authority)) {
            if (docId.startsWith("raw:")) {
                String p = docId.substring(4);
                return p.startsWith("/") && !p.contains("/../") && !p.endsWith("/..") ? p : null;
            }
            return null;
        }
        if (!EXTERNAL.equals(authority)) return null;
        int c = docId.indexOf(':');
        if (c <= 0) return null;
        String vol = docId.substring(0, c), rel = docId.substring(c + 1);
        if (rel.contains("../") || rel.equals("..") || rel.endsWith("/..")) return null;
        String base;
        if (vol.equals("primary")) base = primaryRoot;
        else if (vol.equals("home")) base = primaryRoot + "/Documents";
        else if (vol.matches("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}")) base = "/storage/" + vol;
        else return null;
        if (base == null || base.isEmpty()) return null;
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        while (rel.startsWith("/")) rel = rel.substring(1);
        return rel.isEmpty() ? base : base + "/" + rel;
    }
}
