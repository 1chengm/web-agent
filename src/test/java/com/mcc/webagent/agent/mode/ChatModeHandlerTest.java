package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.tool.ChannelTaskInspectTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ChatModeHandler} 三态提示词精准路由（Web / IM 私聊 / IM 群聊）、L2 只读工具按渠道挂载与关键提示词规则单元测试。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class ChatModeHandlerTest {

    @Test
    void selectsDistinctSystemPromptAndMountsInspectToolOnlyForImChannels() {
        HarnessAgentExecutor executor = mock(HarnessAgentExecutor.class);
        ChannelTaskInspectTool inspectTool = mock(ChannelTaskInspectTool.class);
        when(inspectTool.getName()).thenReturn(ChannelTaskInspectTool.TOOL_NAME);
        ChatModeHandler handler = new ChatModeHandler(executor, inspectTool);

        ChannelTaskWindowParam dmWindow = ChannelTaskWindowParam.of("qq_bot", "app1", "dm", "u1");
        TurnExecutionContext webCtx = ctx(ChannelTypeEnum.WEB, ChannelChatScopeEnum.DM, false, null);
        TurnExecutionContext imDmCtx = ctx(ChannelTypeEnum.QQ_BOT, ChannelChatScopeEnum.DM, false, dmWindow);
        TurnExecutionContext feishuDmCtx = ctx(ChannelTypeEnum.FEISHU, ChannelChatScopeEnum.DM, false, null);
        TurnExecutionContext groupCtx = ctx(ChannelTypeEnum.QQ_BOT, ChannelChatScopeEnum.GROUP, true, null);

        assertThat(ChatModeHandler.resolveSystemPrompt(webCtx)).isEqualTo(AgentPromptConstant.CHAT_SYSTEM_PROMPT);
        assertThat(ChatModeHandler.resolveSystemPrompt(imDmCtx)).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);
        assertThat(ChatModeHandler.resolveSystemPrompt(feishuDmCtx)).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);
        assertThat(ChatModeHandler.resolveSystemPrompt(groupCtx)).isEqualTo(AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT);

        // IM 私聊：挂载 inspect_channel_task 并把当前窗口注入 RuntimeContext
        handler.execute(imDmCtx, h -> {});
        ArgumentCaptor<HarnessRunSpec> imSpecCaptor = ArgumentCaptor.forClass(HarnessRunSpec.class);
        verify(executor).execute(eq(imDmCtx), imSpecCaptor.capture(), any());
        assertThat(imSpecCaptor.getValue().systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);
        assertThat(imSpecCaptor.getValue().toolkitSupplier()).isNotNull();
        assertThat(imSpecCaptor.getValue().toolkitSupplier().get().getTool(ChannelTaskInspectTool.TOOL_NAME)).isSameAs(inspectTool);
        assertThat(imSpecCaptor.getValue().contextCustomizer()).isNotNull();
        RuntimeContext rc = RuntimeContext.builder().userId("18").sessionId("chat-100").build();
        imSpecCaptor.getValue().contextCustomizer().accept(rc);
        assertThat(rc.get(ChannelTaskWindowParam.class)).isEqualTo(dmWindow);

        // Web 工作台：绝不挂载 IM 专属只读工具
        handler.execute(webCtx, h -> {});
        ArgumentCaptor<HarnessRunSpec> webSpecCaptor = ArgumentCaptor.forClass(HarnessRunSpec.class);
        verify(executor).execute(eq(webCtx), webSpecCaptor.capture(), any());
        assertThat(webSpecCaptor.getValue().systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_SYSTEM_PROMPT);
        assertThat(webSpecCaptor.getValue().toolkitSupplier()).isNull();
        assertThat(webSpecCaptor.getValue().contextCustomizer()).isNull();

        assertThat(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT).contains("/stop", "<recent_channel_tasks>", "<recent_channel_activity>", "inspect_channel_task");
        assertThat(AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT).contains("/stop", "/publish", "<recent_channel_tasks>", "<recent_channel_activity>", "inspect_channel_task");
        assertThat(AgentPromptConstant.PPT_SYSTEM_PROMPT).contains("editorial", "corporate", "dark", "minimal", "兜底");
    }

    private static TurnExecutionContext ctx(
            ChannelTypeEnum channel,
            ChannelChatScopeEnum scope,
            boolean disableLtm,
            ChannelTaskWindowParam window) {
        return new TurnExecutionContext(
                18L, 100L, 200L, "chat-100", AgentModeEnum.CHAT, null,
                "你好", List.of(), List.of(), true, true, null, new AtomicBoolean(false),
                disableLtm ? "group:qq_bot:g1" : "18", channel, scope, disableLtm, null, window);
    }
}
