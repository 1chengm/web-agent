package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.tool.ChannelTaskInspectTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.strategy.chat.ChatSceneExecutor;
import com.mcc.webagent.strategy.chat.ImDmChatSceneStrategy;
import com.mcc.webagent.strategy.chat.ImGroupChatSceneStrategy;
import com.mcc.webagent.strategy.chat.WebChatSceneStrategy;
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
 * {@link ChatModeHandler} + {@link ChatSceneExecutor} 三态场景策略（Web / IM 私聊 / IM 群聊）
 * 提示词路由、L2 只读工具按渠道挂载与 {@code profileKey} 缓存变体隔离单元测试。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class ChatModeHandlerTest {

    @Test
    void selectsDistinctSceneStrategyProfileAndMountsInspectToolOnlyForImChannels() {
        HarnessAgentExecutor executor = mock(HarnessAgentExecutor.class);
        ChannelTaskInspectTool inspectTool = mock(ChannelTaskInspectTool.class);
        when(inspectTool.getName()).thenReturn(ChannelTaskInspectTool.TOOL_NAME);

        ChatSceneExecutor sceneExecutor = new ChatSceneExecutor(List.of(
                new ImGroupChatSceneStrategy(inspectTool),
                new ImDmChatSceneStrategy(inspectTool),
                new WebChatSceneStrategy()));
        ChatModeHandler handler = new ChatModeHandler(executor, sceneExecutor);

        ChannelTaskWindowParam dmWindow = ChannelTaskWindowParam.of("qq_bot", "app1", "dm", "u1");
        TurnExecutionContext webCtx = ctx(ChannelTypeEnum.WEB, ChannelChatScopeEnum.DM, false, null);
        TurnExecutionContext imDmCtx = ctx(ChannelTypeEnum.QQ_BOT, ChannelChatScopeEnum.DM, false, dmWindow);
        TurnExecutionContext feishuDmCtx = ctx(ChannelTypeEnum.FEISHU, ChannelChatScopeEnum.DM, false, null);
        TurnExecutionContext groupCtx = ctx(ChannelTypeEnum.QQ_BOT, ChannelChatScopeEnum.GROUP, true, null);

        HarnessRunSpec webSpec = sceneExecutor.buildRunSpec(webCtx);
        HarnessRunSpec imDmSpec = sceneExecutor.buildRunSpec(imDmCtx);
        HarnessRunSpec feishuDmSpec = sceneExecutor.buildRunSpec(feishuDmCtx);
        HarnessRunSpec groupSpec = sceneExecutor.buildRunSpec(groupCtx);

        assertThat(webSpec.profileKey()).isEqualTo(WebChatSceneStrategy.PROFILE_KEY);
        assertThat(webSpec.systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_SYSTEM_PROMPT);
        assertThat(imDmSpec.profileKey()).isEqualTo(ImDmChatSceneStrategy.PROFILE_KEY);
        assertThat(imDmSpec.systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);
        assertThat(feishuDmSpec.profileKey()).isEqualTo(ImDmChatSceneStrategy.PROFILE_KEY);
        assertThat(feishuDmSpec.systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT);
        assertThat(groupSpec.profileKey()).isEqualTo(ImGroupChatSceneStrategy.PROFILE_KEY);
        assertThat(groupSpec.systemPrompt()).isEqualTo(AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT);

        // IM 私聊：挂载 inspect_channel_task 并把当前窗口注入 RuntimeContext
        handler.execute(imDmCtx, h -> {});
        ArgumentCaptor<HarnessRunSpec> imSpecCaptor = ArgumentCaptor.forClass(HarnessRunSpec.class);
        verify(executor).execute(eq(imDmCtx), imSpecCaptor.capture(), any());
        assertThat(imSpecCaptor.getValue().profileKey()).isEqualTo("im-dm");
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
        assertThat(webSpecCaptor.getValue().profileKey()).isEqualTo("web");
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
