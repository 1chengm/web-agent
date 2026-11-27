package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 静态站点构建产物安全与路径校验结果传输对象。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DistValidationDTO {

    /**
     * 是否通过全量安全与路径校验。
     */
    private boolean valid;

    /**
     * 归档内有效文件总数。
     */
    private int fileCount;

    /**
     * 解压后总字节数。
     */
    private long totalBytes;

    /**
     * 产物内容确定性 SHA-256 哈希。
     */
    private String contentHash;

    /**
     * 校验失败错误列表（通过时为空列表）。
     */
    private List<String> errors;
}
