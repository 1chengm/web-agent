package com.mcc.webagent.strategy.chat;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.tool.ChannelTaskInspectTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * IM 群聊（飞书/QQ Group）主干对话场景策略：禁用个人长期记忆，挂载当前群窗口只读 {@code inspect_channel_task} 工具。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Order(10)
@Component
public class ImGroupChatSceneStrategy extends AbstractImChatSceneStrategy {

    public static final String PROFILE_KEY = "im-group";

    public ImGroupChatSceneStrategy(ChannelTaskInspectTool channelTaskInspectTool) {
        super(channelTaskInspectTool);
    }

    @Override
    public String profileKey() {
        return PROFILE_KEY;
    }

    @Override
    public boolean supports(TurnExecutionContext ctx) {
        return ctx != null && ctx.disableLongTermMemory();
    }

    @Override
    protected String systemPrompt() {
        return AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT;
    }
}
