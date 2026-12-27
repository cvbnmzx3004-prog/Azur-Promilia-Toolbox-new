package com.azp.defog.mapnav;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

/**
 * 「普罗米利亚星图」项目的一个来源：压缩包（zip）或文件夹。导入逻辑只认这个接口，不关心文件在哪。
 * 路径一律是相对路径、用 '/' 分隔（zip 里的反斜杠已换成 '/'）。纯 Java，没有 android 依赖。
 */
public interface PackSource extends Closeable {

    /** 给人看的名字（文件名 / 文件夹名） */
    String label();

    /** 所有需要的文件（不含目录项与 exe 等可执行文件）的相对路径 → 字节数。zip 一次枚举；文件夹递归，有数量上限 */
    Map<String, Long> index() throws IOException;

    /** 打开一个文件；不存在抛 IOException。调用者负责关闭 */
    InputStream open(String path) throws IOException;
}
