package com.mcc.webagent.model.param;

import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 渠道策略出站文件交付参数对象（封装多参数以满足单方法不超过 2 参规范）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelFileReplyParam {

    /**
     * 基础出站目标与被动回复锚点上下文。
     */
    private ChannelOutboundReplyDTO reply;

    /**
     * 交付展示文件名（如 {@code deck-42.pptx}）。
     */
    private String filename;

    /**
     * 文件二进制字节内容（飞书直传或 QQ 本地非 HTTPS 降级 Base64 时使用，可为空）。
     */
    private byte[] fileBytes;

    /**
     * 带 {@code .pptx} 后缀的公网 HMAC 签名下载链接（QQ 富媒体优先通过 {@code url} 传输）。
     */
    private String publicSignedUrl;

    /**
     * 文件 MIME 类型。
     */
    private String contentType;
}
