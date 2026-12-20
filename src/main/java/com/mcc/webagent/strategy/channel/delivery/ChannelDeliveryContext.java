package com.mcc.webagent.strategy.channel.delivery;

import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * IM 轮次终态交付上下文：纯数据载体，承载入站元数据、群聊标记、任务卡及轮次完成结果。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelDeliveryContext {

    private ChannelInboundMessageDTO inbound;

    private boolean group;

    private ChannelTaskPO task;

    private TurnCompletionResult result;
}
