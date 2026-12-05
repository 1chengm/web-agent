package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * QQ 开放平台 OpenAPI v2 富媒体文件上传并发送参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QqUploadMediaParam {

    private ChannelChatScopeEnum chatScope;

    /**
     * 目标接收者 ID（私聊填 {@code user_openid}，群聊填 {@code group_openid}）。
     */
    private String targetId;

    /**
     * 被动回复锚点 {@code msg_id}。
     */
    private String msgId;

    /**
     * 展示文件名（如 {@code deck-42.pptx}）。
     */
    private String filename;

    /**
     * 仅在无公网 HTTPS 地址（本地开发态）时降级使用的文件字节数组。
     */
    private byte[] fileBytes;

    /**
     * 带 {@code .pptx} 后缀的公网 HTTPS HMAC 签名下载链接（优先通过 {@code url} 字段零堆膨胀传输）。
     */
    private String publicSignedUrl;

    /**
     * QQ 富媒体文件类型：4 = 通用文件（{@code .pptx} 等）。
     */
    @Builder.Default
    private int fileType = 4;
}
