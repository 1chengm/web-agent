package com.mcc.webagent.strategy.channel;

import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.dto.ChannelInboundAttachmentDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.param.ChannelAttachmentDownloadParam;
import com.mcc.webagent.model.param.ChannelFileReplyParam;

import java.util.List;

/**
 * IM 多渠道出站适配策略接口（支持飞书、QQ 机器人及预留 {@link ChannelTypeEnum#TELEGRAM} 零侵入扩展）：
 * 仅收敛纯粹的出站发送契约，渠道启停与 {@code appId} 等配置元信息统一归口 {@code WebAgentProperties.Channel}。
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

    /**
     * 下载渠道入站消息携带的文件或图片附件字节流（默认不支持，返回 {@code null}）。
     */
    default byte[] downloadInboundAttachment(ChannelAttachmentDownloadParam param) {
        return null;
    }

    /**
     * 按引用定位键按需拉取被引用父消息中的附件元数据（如飞书 {@code parent_id}；平台不支持反查时默认返回空列表）。
     */
    default List<ChannelInboundAttachmentDTO> fetchQuotedAttachments(String quotedMessageRefKey) {
        return List.of();
    }
}
