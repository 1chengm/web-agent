package com.mcc.webagent.strategy.channel.delivery;

import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.channel.util.ChannelReplySender;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;

/**
 * IM 轮次终态交付上下文值对象，绑定当前出站适配器、入站元数据、任务卡及轮次完成结果。
 *
 * @author web-agent
 * @since 2026-12-06
 */
public record ChannelDeliveryContext(
        ChannelAdapterStrategy adapter,
        ChannelInboundMessageDTO inbound,
        boolean group,
        ChannelTaskPO task,
        TurnCompletionResult result) {

    /**
     * 安全向当前入站来源发送文本回复。
     */
    public void replyText(String text) {
        ChannelReplySender.safeReplyText(adapter, inbound, text);
    }
}
