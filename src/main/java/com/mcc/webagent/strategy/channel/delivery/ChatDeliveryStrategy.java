package com.mcc.webagent.strategy.channel.delivery;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 纯聊天模式（{@code CHAT}）IM 终态交付策略：直接回推主干助手文本正文。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Component
@RequiredArgsConstructor
public class ChatDeliveryStrategy implements ChannelDeliveryStrategy {

    private final ChannelAdapterExecutor adapterExecutor;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.CHAT;
    }

    @Override
    public void deliver(ChannelDeliveryContext ctx) {
        String text = StringUtils.hasText(ctx.getResult().assistantText())
                ? ctx.getResult().assistantText()
                : "处理完成。";
        adapterExecutor.replyText(ctx.getInbound(), text);
    }
}
