package com.mcc.webagent.strategy.channel;

import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.param.ChannelAttachmentDownloadParam;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.FeishuDownloadResourceParam;
import com.mcc.webagent.model.param.FeishuSendMessageParam;
import com.mcc.webagent.model.param.FeishuUploadFileParam;
import com.mcc.webagent.rpc.http.FeishuBotHttpClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 飞书机器人渠道薄策略实现：将统一出站 DTO/Param 委托给纯出站防腐层 {@link FeishuBotHttpClient}。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class FeishuChannelStrategy implements ChannelAdapterStrategy {

    private final FeishuBotHttpClient feishuBotHttpClient;

    @Override
    public ChannelTypeEnum channelType() {
        return ChannelTypeEnum.FEISHU;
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

    @Override
    public byte[] downloadInboundAttachment(ChannelAttachmentDownloadParam param) {
        return feishuBotHttpClient.downloadMessageResource(FeishuDownloadResourceParam.builder()
                .messageId(param.getMessageId())
                .fileKey(param.getAttachment().getResourceLocator())
                .resourceType(param.getAttachment().getResourceType())
                .maxBytes(param.getMaxBytes())
                .build());
    }
}
