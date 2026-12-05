package com.mcc.webagent.model.dto;

import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 统一 IM 渠道出站被动回复 DTO。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelOutboundReplyDTO {

    private ChannelTypeEnum channelType;

    private String appId;

    private ChannelChatScopeEnum chatScope;

    /**
     * 出站目标窗口 ID（飞书 {@code chat_id}；QQ 私聊 {@code user_openid} 或群聊 {@code group_openid}）。
     */
    private String externalChatId;

    private String externalUserId;

    /**
     * 被动回复锚点消息 ID（飞书 {@code message_id} / QQ {@code msg_id}）。
     */
    private String replyToMessageId;

    /**
     * 回复正文内容。
     */
    private String text;

    /**
     * 基于入站消息上下文构造同会话被动回复对象。
     */
    public static ChannelOutboundReplyDTO fromInbound(ChannelInboundMessageDTO inbound, String text) {
        if (inbound == null) {
            return ChannelOutboundReplyDTO.builder().text(text).build();
        }
        String targetChatId = (inbound.getExternalChatId() != null && !inbound.getExternalChatId().isBlank())
                ? inbound.getExternalChatId()
                : inbound.resolveBindingChatId();
        return ChannelOutboundReplyDTO.builder()
                .channelType(inbound.getChannelType())
                .appId(inbound.getAppId())
                .chatScope(inbound.getChatScope())
                .externalChatId(targetChatId)
                .externalUserId(inbound.getExternalUserId())
                .replyToMessageId(inbound.getMessageId())
                .text(text)
                .build();
    }
}
