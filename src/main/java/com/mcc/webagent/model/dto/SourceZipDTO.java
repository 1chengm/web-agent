package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 站点不可变源码 ZIP 归档传输对象（用于二进制流下载）。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SourceZipDTO {

    /**
     * 下载响应建议文件名（含 {@code .zip} 后缀）。
     */
    private String filename;

    /**
     * UTF-8 ZIP 归档字节数组。
     */
    private byte[] bytes;
}
