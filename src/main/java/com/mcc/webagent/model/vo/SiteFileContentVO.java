package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 站点单个源码文件内容视图对象（对应 {@code GET /api/sites/{id}/files/content}）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SiteFileContentVO {

    /**
     * 规范化后的文件相对路径。
     */
    private String path;

    /**
     * UTF-8 编码的源码文本内容。
     */
    private String content;
}
