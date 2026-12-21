package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.tool.ChannelTaskInspectTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.strategy.chat.ChatSceneExecutor;
import com.mcc.webagent.strategy.chat.ImDmChatSceneStrategy;
import com.mcc.webagent.strategy.chat.ImGroupChatSceneStrategy;
import com.mcc.webagent.strategy.chat.WebChatSceneStrategy;
import io.agentscope.core.model.Model;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.remote.store.BaseStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 场景缓存键隔离、{@link HarnessAgentExecutor} 构建及 {@link ChatModeHandler} 群聊提示词切换单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class HarnessAgentExecutorMemoryIsolationTest {

    @Test
    void shouldIsolateAgentCacheKeyByModeAndProfileKey() {
        TurnExecutionContext groupCtx = TurnExecutionContext.builder()
                .userId(900L)
                .conversationId(99L)
                .turnId(1001L)
                .sessionId("chat-99")
                .mode(AgentModeEnum.CHAT)
                .userContent("你好")
                .enableThinking(true)
                .agentUserKey("group:qq_bot:grp-88")
                .sourceChannel(ChannelTypeEnum.QQ_BOT)
                .sourceScope(ChannelChatScopeEnum.GROUP)
                .disableLongTermMemory(true)
                .promptPrefix("[发言人: 群友#a3f9] ")
                .build();

        assertEquals("group:qq_bot:grp-88", groupCtx.resolveAgentUserKey());
        assertEquals("[发言人: 群友#a3f9] 你好", groupCtx.buildPrefixedUserContent());
        assertEquals("你好", groupCtx.userContent());

        HarnessRunSpec webSpec = HarnessRunSpec.simple(AgentModeEnum.CHAT, "web", ModelSlotEnum.CHAT, "sys", 12, "hi");
        HarnessRunSpec imDmSpec = HarnessRunSpec.simple(AgentModeEnum.CHAT, "im-dm", ModelSlotEnum.CHAT, "sys", 12, "hi");
        HarnessRunSpec imGroupSpec = HarnessRunSpec.simple(AgentModeEnum.CHAT, "im-group", ModelSlotEnum.CHAT, "sys", 12, "hi");
        HarnessAgentExecutor.AgentCacheKey webChatKey = HarnessAgentExecutor.AgentCacheKey.from(webSpec);
        HarnessAgentExecutor.AgentCacheKey imDmChatKey = HarnessAgentExecutor.AgentCacheKey.from(imDmSpec);
        HarnessAgentExecutor.AgentCacheKey imGroupChatKey = HarnessAgentExecutor.AgentCacheKey.from(imGroupSpec);
        assertEquals(new HarnessAgentExecutor.AgentCacheKey(AgentModeEnum.CHAT, "web"), webChatKey);
        assertNotEquals(webChatKey, imDmChatKey);
        assertNotEquals(imDmChatKey, imGroupChatKey);
        assertNotEquals(webChatKey, imGroupChatKey);

        TurnExecutionContext dmCtx = TurnExecutionContext.builder()
                .userId(7L)
                .conversationId(12L)
                .turnId(1002L)
                .sessionId("chat-12")
                .mode(AgentModeEnum.CHAT)
                .userContent("你好")
                .build();
        assertEquals("7", dmCtx.resolveAgentUserKey());
        assertFalse(dmCtx.disableLongTermMemory());
        assertEquals(ChannelTypeEnum.WEB, dmCtx.sourceChannel());
        assertEquals(ChannelChatScopeEnum.DM, dmCtx.sourceScope());
    }

    @Test
    void shouldBuildAgentWithDefaultEnabledMemoryAndSharedStore() {
        WebAgentProperties props = new WebAgentProperties();
        ModelFactory modelFactory = Mockito.mock(ModelFactory.class);
        Model chatModel = Mockito.mock(Model.class);
        when(modelFactory.resolve(any()))
                .thenReturn(new ModelFactory.ResolvedModel(ModelSlotEnum.CHAT, "chat", "qwen4-max", chatModel));

        DistributedStore distributedStore = Mockito.mock(DistributedStore.class);
        AgentStateStore stateStore = Mockito.mock(AgentStateStore.class);
        BaseStore baseStore = Mockito.mock(BaseStore.class);
        when(distributedStore.agentStateStore()).thenReturn(stateStore);
        when(distributedStore.baseStore()).thenReturn(baseStore);

        HarnessAgentExecutor executor = new HarnessAgentExecutor(
                props, modelFactory, distributedStore, new SharedUserMemoryStore(baseStore), null);

        HarnessRunSpec chatSpec = HarnessRunSpec.simple(
                AgentModeEnum.CHAT,
                ModelSlotEnum.CHAT,
                AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT,
                12,
                "[发言人: 群友#a3f9] 你好");

        HarnessAgent agent = executor.buildAgent(chatSpec);
        assertNotNull(agent);
        agent.close();
    }

    @Test
    void shouldSwitchToGroupSystemPromptWithoutMemoryToolsInChatModeHandler() {
        HarnessAgentExecutor executor = Mockito.mock(HarnessAgentExecutor.class);
        ChannelTaskInspectTool inspectTool = Mockito.mock(ChannelTaskInspectTool.class);
        ChatSceneExecutor sceneExecutor = new ChatSceneExecutor(List.of(
                new ImGroupChatSceneStrategy(inspectTool),
                new ImDmChatSceneStrategy(inspectTool),
                new WebChatSceneStrategy()));
        ChatModeHandler handler = new ChatModeHandler(executor, sceneExecutor);

        TurnExecutionContext groupCtx = TurnExecutionContext.builder()
                .userId(900L)
                .conversationId(99L)
                .turnId(1001L)
                .sessionId("chat-99")
                .mode(AgentModeEnum.CHAT)
                .userContent("帮我总结一下")
                .enableThinking(true)
                .agentUserKey("group:feishu:oc_1")
                .sourceChannel(ChannelTypeEnum.FEISHU)
                .sourceScope(ChannelChatScopeEnum.GROUP)
                .disableLongTermMemory(true)
                .promptPrefix("[发言人: 张三] ")
                .build();

        handler.execute(groupCtx, null);

        ArgumentCaptor<HarnessRunSpec> specCaptor = ArgumentCaptor.forClass(HarnessRunSpec.class);
        verify(executor).execute(eq(groupCtx), specCaptor.capture(), any());
        assertEquals(AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT, specCaptor.getValue().systemPrompt());
        assertFalse(specCaptor.getValue().systemPrompt().contains("memory_save"));
        assertFalse(specCaptor.getValue().systemPrompt().contains("memory_search"));
        assertEquals("[发言人: 张三] 帮我总结一下", specCaptor.getValue().effectiveUserInput());
    }
}
