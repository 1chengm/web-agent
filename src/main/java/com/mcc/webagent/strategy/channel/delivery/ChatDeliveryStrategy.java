package com.mcc.webagent.strategy.channel.delivery;

import com.mcc.webagent.common.enums.AgentModeEnum;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 纯聊天模式（{@code CHAT}）IM 终态交付策略：直接回推主干助手文本正文。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Component
public class ChatDeliveryStrategy implements ChannelDeliveryStrategy {

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.CHAT;
    }

    @Override
    public void deliver(ChannelDeliveryContext ctx) {
        String text = StringUtils.hasText(ctx.result().assistantText())
                ? ctx.result().assistantText()
                : "处理完成。";
        ctx.replyText(text);
    }
}
