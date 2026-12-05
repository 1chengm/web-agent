package com.mcc.webagent.strategy.channel;

import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.param.ChannelFileReplyParam;

/**
 * IM 多渠道出站适配策略接口（支持飞书、QQ 机器人及预留 {@link ChannelTypeEnum#TELEGRAM} 零侵入扩展）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public interface ChannelAdapterStrategy {

    /**
     * 返回当前策略对应的渠道枚举。
     */
    ChannelTypeEnum channelType();

    /**
     * 判断当前渠道是否已在配置中启用且凭据完整。
     */
    boolean isEnabled();

    /**
     * 返回当前渠道配置的机器人应用 ID（未配置时返回空串）。
     */
    String appId();

    /**
     * 发送纯文本被动回复。
     *
     * @param reply 出站回复上下文与文本正文
     * @return 平台返回的出站消息 ID（可为空串）
     */
    String sendTextReply(ChannelOutboundReplyDTO reply);

    /**
     * 判断该渠道交付文件时是否优先直接拉取公网签名下载链接（无需服务端提前将完整文件字节读入内存）。
     *
     * @param publicSignedUrl 带 HMAC 签名的公开下载 URL
     * @return 为 {@code true} 时表示渠道可直接基于 URL 拉取文件
     */
    default boolean prefersPublicFileUrl(String publicSignedUrl) {
        return false;
    }

    /**
     * 交付二进制文件产物（如 {@code .pptx}）：
     * 飞书直传 {@code fileBytes} 拿 {@code file_key} 发送；QQ 优先使用公网 {@code publicSignedUrl} 走富媒体 URL，
     * 本地非 HTTPS 环境降级 {@code fileBytes} Base64。
     *
     * @param param 文件交付参数对象
     */
    void sendFileReply(ChannelFileReplyParam param);
}
