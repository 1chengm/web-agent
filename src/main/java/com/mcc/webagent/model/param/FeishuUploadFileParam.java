package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 飞书文件上传并发送消息参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeishuUploadFileParam {

    private String replyToMessageId;

    private String chatId;

    private String filename;

    private byte[] fileBytes;

    /**
     * 飞书文件类型枚举字符串（默认 {@code stream}，适配 {@code .pptx} 等通用文件）。
     */
    @Builder.Default
    private String fileType = "stream";
}
