package com.mcc.webagent.site.vo;

/**
 * Vue 项目源码 ZIP 下载归档视图对象。
 *
 * @param filename 下载展示文件名（含 {@code .zip} 后缀）
 * @param bytes    ZIP 压缩包二进制字节内容
 * @author mcc
 * @since 2026-11-26
 */
public record SourceZipVO(String filename, byte[] bytes) {
}
