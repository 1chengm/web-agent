package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.tool.ChannelTaskInspectTool;
import com.mcc.webagent.agent.tool.RenderInteractiveWidgetTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ChatModeHandler} 三态场景（Web / IM 私聊 / IM 群聊）
 * 提示词路由、L2 只读工具按渠道挂载与 {@code profileKey} 缓存变体隔离单元测试。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class ChatModeHandlerTest {

    @Test
    void selectsDistinctSceneProfileAndMountsInspectToolOnlyForImChannels() {
        HarnessAgentExecutor executor = mock(HarnessAgentExecutor.class);
        ChannelTaskInspectTool inspectTool = mock(ChannelTaskInspectTool.class);
        when(inspectTool.getName()).thenReturn(ChannelTaskInspectTool.TOOL_NAME);
        RenderInteractiveWidgetTool widgetTool = mock(RenderInteractiveWidgetTool.class);
        when(widgetTool.getName()).thenReturn(RenderInteractiveWidgetTool.TOOL_NAME);

        ChatModeHandler handler = new ChatModeHandler(executor, inspectTool, widgetTool);

        ChannelTaskWindowParam dmWindow = ChannelTaskWindowParam.of("qq_bot", "app1", "dm", "u1");
        TurnExecutionContext webCtx = ctx(ChannelTypeEnum.WEB, ChannelChatScopeEnum.DM, false, null);
        TurnExecutionContext webEphemeralCtx = ctx(ChannelTypeEnum.WEB, ChannelChatScopeEnum.DM, true, null);
        TurnExecutionContext imDmCtx = ctx(ChannelTypeEnum.QQ_BOT, ChannelChatScopeEnum.DM, false, dmWindow);
        TurnExecutionContext feishuDmCtx = ctx(ChannelTypeEnum.FEISHU, ChannelChatScopeEnum.DM, false, null);
        TurnExecutionContext groupCtx = ctx(ChannelTypeEnum.QQ_BOT, ChannelChatScopeEnum.GROUP, true, null);

        HarnessRunSpec webSpec = handler.buildRunSpec(webCtx);
        HarnessRunSpec webEphemeralSpec = handler.buildRunSpec(webEphemeralCtx);
        HarnessRunSpec imDmSpec = handler.buildRunSpec(imDmCtx);
        HarnessRunSpec feishuDmSpec = handler.buildRunSpec(feishuDmCtx);
        HarnessRunSpec groupSpec = handler.buildRunSpec(groupCtx);

        assertThat(webSpec.profileKey()).isEqualTo(ChatModeHandler.PROFILE_WEB);
        assertThat(webSpec.systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_SYSTEM_PROMPT);
        assertThat(webSpec.disableLongTermMemory()).isFalse();

        // Web 关闭长期记忆时不得误匹配 IM 群聊或挂载 IM 工具，且挂载 Web 交互组件工具并隔离缓存键
        assertThat(webEphemeralSpec.profileKey()).isEqualTo(ChatModeHandler.PROFILE_WEB_EPHEMERAL);
        assertThat(webEphemeralSpec.systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_SYSTEM_PROMPT);
        assertThat(webEphemeralSpec.disableLongTermMemory()).isTrue();
        assertThat(webEphemeralSpec.toolkitSupplier()).isNotNull();
        assertThat(webEphemeralSpec.toolkitSupplier().get().getTool(RenderInteractiveWidgetTool.TOOL_NAME))
                .isSameAs(widgetTool);
        assertThat(webEphemeralSpec.toolkitSupplier().get().getTool(ChannelTaskInspectTool.TOOL_NAME))
                .isNull();

        assertThat(imDmSpec.profileKey()).isEqualTo(ChatModeHandler.PROFILE_IM_DM);
        assertThat(imDmSpec.systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);
        assertThat(imDmSpec.disableLongTermMemory()).isFalse();

        assertThat(feishuDmSpec.profileKey()).isEqualTo(ChatModeHandler.PROFILE_IM_DM);
        assertThat(feishuDmSpec.systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);

        assertThat(groupSpec.profileKey()).isEqualTo(ChatModeHandler.PROFILE_IM_GROUP);
        assertThat(groupSpec.systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT);
        assertThat(groupSpec.disableLongTermMemory()).isTrue();

        // IM 私聊：挂载 inspect_channel_task 并把当前窗口注入 RuntimeContext
        handler.execute(imDmCtx, h -> {});
        ArgumentCaptor<HarnessRunSpec> imSpecCaptor = ArgumentCaptor.forClass(HarnessRunSpec.class);
        verify(executor).execute(eq(imDmCtx), imSpecCaptor.capture(), any());
        assertThat(imSpecCaptor.getValue().profileKey()).isEqualTo("im-dm");
        assertThat(imSpecCaptor.getValue().systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);
        assertThat(imSpecCaptor.getValue().toolkitSupplier()).isNotNull();
        assertThat(imSpecCaptor.getValue().toolkitSupplier().get().getTool(ChannelTaskInspectTool.TOOL_NAME)).isSameAs(inspectTool);
        assertThat(imSpecCaptor.getValue().toolkitSupplier().get().getTool(RenderInteractiveWidgetTool.TOOL_NAME)).isNull();
        assertThat(imSpecCaptor.getValue().contextCustomizer()).isNotNull();
        RuntimeContext rc = RuntimeContext.builder().userId("18").sessionId("chat-100").build();
        imSpecCaptor.getValue().contextCustomizer().accept(rc);
        assertThat(rc.get(ChannelTaskWindowParam.class)).isEqualTo(dmWindow);

        // Web 工作台：挂载交互式卡片工具，绝不挂载 IM 专属只读工具
        handler.execute(webCtx, h -> {});
        ArgumentCaptor<HarnessRunSpec> webSpecCaptor = ArgumentCaptor.forClass(HarnessRunSpec.class);
        verify(executor).execute(eq(webCtx), webSpecCaptor.capture(), any());
        assertThat(webSpecCaptor.getValue().profileKey()).isEqualTo("web");
        assertThat(webSpecCaptor.getValue().systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_SYSTEM_PROMPT);
        assertThat(webSpecCaptor.getValue().toolkitSupplier()).isNotNull();
        assertThat(webSpecCaptor.getValue().toolkitSupplier().get().getTool(RenderInteractiveWidgetTool.TOOL_NAME))
                .isSameAs(widgetTool);
        assertThat(webSpecCaptor.getValue().toolkitSupplier().get().getTool(ChannelTaskInspectTool.TOOL_NAME))
                .isNull();
        assertThat(webSpecCaptor.getValue().contextCustomizer()).isNull();

        assertThat(AgentPromptConstant.CHAT_SYSTEM_PROMPT).contains("render_interactive_widget", "waBridge.sendPrompt");
        assertThat(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT).doesNotContain("render_interactive_widget");
        assertThat(AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT).doesNotContain("render_interactive_widget");

        assertThat(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT).contains("/stop", "<recent_channel_tasks>", "<recent_channel_activity>", "inspect_channel_task");
        assertThat(AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT).contains("/stop", "<recent_channel_tasks>", "<recent_channel_activity>", "inspect_channel_task");
        assertThat(AgentPromptConstant.PPT_SYSTEM_PROMPT).contains("editorial", "corporate", "dark", "minimal", "兜底");
    }

    private static TurnExecutionContext ctx(
            ChannelTypeEnum channel,
            ChannelChatScopeEnum scope,
            boolean disableLtm,
            ChannelTaskWindowParam window) {
        return TurnExecutionContext.builder()
                .userId(18L)
                .conversationId(100L)
                .turnId(200L)
                .sessionId("chat-100")
                .mode(AgentModeEnum.CHAT)
                .userContent("你好")
                .enableThinking(true)
                .enableWebSearch(true)
                .agentUserKey(disableLtm ? "group:qq_bot:g1" : "18")
                .sourceChannel(channel)
                .sourceScope(scope)
                .disableLongTermMemory(disableLtm)
                .channelWindow(window)
                .build();
    }
}
