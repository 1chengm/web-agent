package com.mcc.webagent.strategy.channel;

import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.dto.ChannelInboundAttachmentDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.param.ChannelAttachmentDownloadParam;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.FeishuDownloadResourceParam;
import com.mcc.webagent.model.param.FeishuSendMessageParam;
import com.mcc.webagent.model.param.FeishuUploadFileParam;
import com.mcc.webagent.rpc.http.FeishuBotHttpClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 飞书机器人渠道薄策略实现：仅将内部统一 DTO/Param 委托给防腐层 {@link FeishuBotHttpClient}，
 * 严禁耦合外部平台 SDK 类型或原始报文解析逻辑。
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
        if (reply == null) {
            return;
        }
        feishuBotHttpClient.uploadAndSendFile(FeishuUploadFileParam.builder()
                .replyToMessageId(reply.getReplyToMessageId())
                .chatId(reply.getExternalChatId())
                .filename(param.getFilename())
                .fileBytes(param.getFileBytes())
                .fileType("stream")
                .build());
    }

    @Override
    public byte[] downloadInboundAttachment(ChannelAttachmentDownloadParam param) {
        ChannelInboundAttachmentDTO att = param.getAttachment();
        return feishuBotHttpClient.downloadMessageResource(FeishuDownloadResourceParam.builder()
                .messageId(att.getSourceMessageId())
                .fileKey(att.getResourceLocator())
                .resourceType(att.getResourceType())
                .maxBytes(param.getMaxBytes())
                .build());
    }

    @Override
    public List<ChannelInboundAttachmentDTO> fetchQuotedAttachments(String quotedMessageRefKey) {
        return feishuBotHttpClient.fetchMessageAttachments(quotedMessageRefKey);
    }
}
