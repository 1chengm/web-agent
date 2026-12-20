package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 渠道无关的 IM 入站附件数据传输对象（顶层 DTO，供网关、渠道策略与入站编排共享）。
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelInboundAttachmentDTO {

    /**
     * 附件文件名（由网关在入口完成清洗兜底）。
     */
    private String filename;

    /**
     * 可选 MIME 内容类型。
     */
    private String contentType;

    /**
     * 渠道资源定位符（如飞书 {@code file_key}/{@code image_key}、QQ 下载 URL）。
     */
    private String resourceLocator;

    /**
     * 渠道资源类型标识（如 {@code file} / {@code image} / {@code attachment}）。
     */
    private String resourceType;

    /**
     * 可选文件体积字节数。
     */
    private Long sizeBytes;

    /**
     * 附件所属原始平台消息 ID（可选；当附件来自引用/父消息时填写父消息 ID，为空时回退当前入站消息 ID）。
     */
    private String sourceMessageId;
}
