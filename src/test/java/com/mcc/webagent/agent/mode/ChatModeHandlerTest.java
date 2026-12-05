package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * {@link ChatModeHandler} 三态提示词精准路由（Web / IM 私聊 / IM 群聊）与关键提示词规则单元测试。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class ChatModeHandlerTest {

    @Test
    void selectsDistinctSystemPromptForWebImDmAndImGroup() {
        HarnessAgentExecutor executor = mock(HarnessAgentExecutor.class);
        ChatModeHandler handler = new ChatModeHandler(executor);

        TurnExecutionContext webCtx = ctx(ChannelTypeEnum.WEB, ChannelChatScopeEnum.DM, false);
        TurnExecutionContext imDmCtx = ctx(ChannelTypeEnum.QQ_BOT, ChannelChatScopeEnum.DM, false);
        TurnExecutionContext feishuDmCtx = ctx(ChannelTypeEnum.FEISHU, ChannelChatScopeEnum.DM, false);
        TurnExecutionContext groupCtx = ctx(ChannelTypeEnum.QQ_BOT, ChannelChatScopeEnum.GROUP, true);

        assertThat(ChatModeHandler.resolveSystemPrompt(webCtx)).isEqualTo(AgentPromptConstant.CHAT_SYSTEM_PROMPT);
        assertThat(ChatModeHandler.resolveSystemPrompt(imDmCtx)).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);
        assertThat(ChatModeHandler.resolveSystemPrompt(feishuDmCtx)).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);
        assertThat(ChatModeHandler.resolveSystemPrompt(groupCtx)).isEqualTo(AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT);

        handler.execute(imDmCtx, h -> {});
        ArgumentCaptor<HarnessRunSpec> specCaptor = ArgumentCaptor.forClass(HarnessRunSpec.class);
        verify(executor).execute(eq(imDmCtx), specCaptor.capture(), any());
        assertThat(specCaptor.getValue().systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);
        assertThat(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT).contains("/stop", "<recent_channel_tasks>");
        assertThat(AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT).contains("/stop", "/publish", "<recent_channel_tasks>");
        assertThat(AgentPromptConstant.PPT_SYSTEM_PROMPT).contains("editorial", "corporate", "dark", "minimal", "兜底");
    }

    private static TurnExecutionContext ctx(ChannelTypeEnum channel, ChannelChatScopeEnum scope, boolean disableLtm) {
        return new TurnExecutionContext(
                18L, 100L, 200L, "chat-100", AgentModeEnum.CHAT, null,
                "你好", List.of(), List.of(), true, true, null, new AtomicBoolean(false),
                disableLtm ? "group:qq_bot:g1" : "18", channel, scope, disableLtm, null);
    }
}
