package com.mcc.webagent.strategy.channel;

import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.QqSendMessageParam;
import com.mcc.webagent.model.param.QqUploadMediaParam;
import com.mcc.webagent.rpc.http.QqBotHttpClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * QQ 开放平台机器人渠道薄策略实现：按 {@code chatScope} 将统一出站请求委托给 {@link QqBotHttpClient}。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class QqBotChannelStrategy implements ChannelAdapterStrategy {

    private final WebAgentProperties properties;

    private final QqBotHttpClient qqBotHttpClient;

    @Override
    public ChannelTypeEnum channelType() {
        return ChannelTypeEnum.QQ_BOT;
    }

    @Override
    public boolean isEnabled() {
        WebAgentProperties.Channel.QqBot cfg = properties.getChannel().getQqBot();
        return cfg != null
                && cfg.isEnabled()
                && StringUtils.hasText(cfg.getAppId())
                && StringUtils.hasText(cfg.getClientSecret());
    }

    @Override
    public String appId() {
        WebAgentProperties.Channel.QqBot cfg = properties.getChannel().getQqBot();
        return cfg != null && cfg.getAppId() != null ? cfg.getAppId().trim() : "";
    }

    @Override
    public String sendTextReply(ChannelOutboundReplyDTO reply) {
        return qqBotHttpClient.sendMessage(QqSendMessageParam.builder()
                .chatScope(reply.getChatScope())
                .targetId(reply.getExternalChatId())
                .content(reply.getText())
                .msgType(0)
                .msgId(reply.getReplyToMessageId())
                .build());
    }

    @Override
    public boolean prefersPublicFileUrl(String publicSignedUrl) {
        return QqBotHttpClient.isPublicHttpsUrl(publicSignedUrl);
    }

    @Override
    public void sendFileReply(ChannelFileReplyParam param) {
        ChannelOutboundReplyDTO reply = param.getReply();
        qqBotHttpClient.uploadAndSendFile(QqUploadMediaParam.builder()
                .chatScope(reply != null ? reply.getChatScope() : null)
                .targetId(reply != null ? reply.getExternalChatId() : null)
                .msgId(reply != null ? reply.getReplyToMessageId() : null)
                .filename(param.getFilename())
                .fileBytes(param.getFileBytes())
                .publicSignedUrl(param.getPublicSignedUrl())
                .fileType(4)
                .build());
    }
}
