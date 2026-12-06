package com.mcc.webagent.strategy.chat;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.tool.ChannelTaskInspectTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * IM 私聊（飞书/QQ DM）主干对话场景策略：保留个人长期记忆，挂载当前窗口只读 {@code inspect_channel_task} 工具。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Order(20)
@Component
public class ImDmChatSceneStrategy extends AbstractImChatSceneStrategy {

    public static final String PROFILE_KEY = "im-dm";

    public ImDmChatSceneStrategy(ChannelTaskInspectTool channelTaskInspectTool) {
        super(channelTaskInspectTool);
    }

    @Override
    public String profileKey() {
        return PROFILE_KEY;
    }

    @Override
    public boolean supports(TurnExecutionContext ctx) {
        return ctx != null && !ctx.disableLongTermMemory() && isImChannel(ctx);
    }

    @Override
    protected String systemPrompt() {
        return AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT;
    }
}
