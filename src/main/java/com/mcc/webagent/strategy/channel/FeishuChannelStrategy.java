package com.mcc.webagent.strategy.channel;

import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.FeishuSendMessageParam;
import com.mcc.webagent.model.param.FeishuUploadFileParam;
import com.mcc.webagent.rpc.http.FeishuBotHttpClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 飞书机器人渠道薄策略实现：将统一出站 DTO/Param 委托给纯出站防腐层 {@link FeishuBotHttpClient}。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class FeishuChannelStrategy implements ChannelAdapterStrategy {

    private final WebAgentProperties properties;

    private final FeishuBotHttpClient feishuBotHttpClient;

    @Override
    public ChannelTypeEnum channelType() {
        return ChannelTypeEnum.FEISHU;
    }

    @Override
    public boolean isEnabled() {
        WebAgentProperties.Channel.Feishu cfg = properties.getChannel().getFeishu();
        return cfg != null
                && cfg.isEnabled()
                && StringUtils.hasText(cfg.getAppId())
                && StringUtils.hasText(cfg.getAppSecret());
    }

    @Override
    public String appId() {
        WebAgentProperties.Channel.Feishu cfg = properties.getChannel().getFeishu();
        return cfg != null && cfg.getAppId() != null ? cfg.getAppId().trim() : "";
    }

    @Override
    public String sendTextReply(ChannelOutboundReplyDTO reply) {
        return feishuBotHttpClient.sendReply(FeishuSendMessageParam.forText(
                reply.getReplyToMessageId(),
                reply.getExternalChatId(),
                reply.getText()));
    }

    @Override
    public void sendFileReply(ChannelFileReplyParam param) {
        ChannelOutboundReplyDTO reply = param.getReply();
        feishuBotHttpClient.uploadAndSendFile(FeishuUploadFileParam.builder()
                .replyToMessageId(reply != null ? reply.getReplyToMessageId() : null)
                .chatId(reply != null ? reply.getExternalChatId() : null)
                .filename(param.getFilename())
                .fileBytes(param.getFileBytes())
                .fileType("stream")
                .build());
    }
}
