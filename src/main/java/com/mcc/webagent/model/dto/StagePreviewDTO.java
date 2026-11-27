package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 静态站点构建产物预览落盘入参传输对象。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StagePreviewDTO {

    /**
     * 所属用户主键 ID。
     */
    private Long userId;

    /**
     * 所属站点主键 ID。
     */
    private Long siteId;

    /**
     * 所属会话主键 ID。
     */
    private Long conversationId;

    /**
     * 触发构建的轮次主键 ID。
     */
    private Long turnId;

    /**
     * 可选站点展示标题。
     */
    private String title;

    /**
     * 前端生产构建产物 {@code dist.tar.gz} 压缩包字节。
     */
    private byte[] distTarGz;

    /**
     * 项目源码快照 {@code src.tar.gz} 压缩包字节。
     */
    private byte[] srcTarGz;
}
