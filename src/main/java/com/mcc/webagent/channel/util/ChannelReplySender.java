package com.mcc.webagent.channel.util;

import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import lombok.extern.slf4j.Slf4j;

/**
 * IM 渠道出站回复安全发送工具：集中处理出站异常捕获与告警日志，避免在编排层到处重复 try-catch。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Slf4j
public final class ChannelReplySender {

    private ChannelReplySender() {
    }

    /**
     * 安全发送文本回复；出站前统一经 {@link ImPlainTextFormatter} 清洗残留 Markdown 语法，
     * 平台接口异常时捕获打告警，不中断主流程或异步交付回调。
     */
    public static void safeReplyText(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String text) {
        if (adapter == null || inbound == null) {
            return;
        }
        String plainText = ImPlainTextFormatter.format(text);
        try {
            adapter.sendTextReply(ChannelOutboundReplyDTO.fromInbound(inbound, plainText));
        } catch (Exception e) {
            log.warn("发送 IM 回复失败（已捕获不中断主流程）：channel={}, scope={}, msgId={}, error={}",
                    inbound.getChannelType() != null ? inbound.getChannelType().getCode() : "unknown",
                    inbound.getChatScope() != null ? inbound.getChatScope().getCode() : "unknown",
                    inbound.getMessageId(),
                    e.getMessage());
        }
    }
}
