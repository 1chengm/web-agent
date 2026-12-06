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
import org.springframework.beans.factory.ObjectProvider;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 双键记忆隔离、群聊无记忆 {@link HarnessAgent} 构建与 {@link ChatModeHandler} 群聊提示词切换单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class HarnessAgentExecutorMemoryIsolationTest {

    @Test
    void shouldUseGroupScopedKeyAndDisableMemoryForGroupConversations() {
        TurnExecutionContext groupCtx = new TurnExecutionContext(
                900L, 99L, 1001L, "chat-99", AgentModeEnum.CHAT, null,
                "你好", Collections.emptyList(), Collections.emptyList(),
                true, false, null, new AtomicBoolean(false),
                "group:qq_bot:grp-88", ChannelTypeEnum.QQ_BOT, ChannelChatScopeEnum.GROUP, true,
                "[发言人: 群友#a3f9] ");

        assertEquals("group:qq_bot:grp-88", groupCtx.resolveAgentUserKey());
        assertTrue(groupCtx.disableLongTermMemory());
        assertEquals("[发言人: 群友#a3f9] 你好", groupCtx.buildPrefixedUserContent());
        assertEquals("你好", groupCtx.userContent());
        // 基于 (mode, profileKey, memoryEnabled) 的缓存键严格隔离 Web Chat / IM DM Chat / IM Group Chat
        HarnessRunSpec webSpec = HarnessRunSpec.simple(AgentModeEnum.CHAT, "web", ModelSlotEnum.CHAT, "sys", 12, "hi");
        HarnessRunSpec imDmSpec = HarnessRunSpec.simple(AgentModeEnum.CHAT, "im-dm", ModelSlotEnum.CHAT, "sys", 12, "hi");
        HarnessRunSpec imGroupSpec = HarnessRunSpec.simple(AgentModeEnum.CHAT, "im-group", ModelSlotEnum.CHAT, "sys", 12, "hi");
        HarnessAgentExecutor.AgentCacheKey webChatKey = HarnessAgentExecutor.AgentCacheKey.from(webSpec, true);
        HarnessAgentExecutor.AgentCacheKey imDmChatKey = HarnessAgentExecutor.AgentCacheKey.from(imDmSpec, true);
        HarnessAgentExecutor.AgentCacheKey imGroupChatKey = HarnessAgentExecutor.AgentCacheKey.from(imGroupSpec, false);
        assertEquals(new HarnessAgentExecutor.AgentCacheKey(AgentModeEnum.CHAT, "web", true), webChatKey);
        assertNotEquals(webChatKey, imDmChatKey);
        assertNotEquals(imDmChatKey, imGroupChatKey);
        assertNotEquals(webChatKey, imGroupChatKey);

        TurnExecutionContext dmCtx = new TurnExecutionContext(
                7L, 12L, 1002L, "chat-12", AgentModeEnum.CHAT, null,
                "你好", null, new AtomicBoolean(false));
        assertEquals("7", dmCtx.resolveAgentUserKey());
        assertFalse(dmCtx.disableLongTermMemory());
        assertEquals("你好", dmCtx.buildPrefixedUserContent());
        assertEquals(ChannelTypeEnum.WEB, dmCtx.sourceChannel());
        assertEquals(ChannelChatScopeEnum.DM, dmCtx.sourceScope());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldBuildGroupAgentWithoutSharedUserMemoryStoreAndRequireItWhenMemoryEnabled() {
        WebAgentProperties props = new WebAgentProperties();
        ModelFactory modelFactory = Mockito.mock(ModelFactory.class);
        Model chatModel = Mockito.mock(Model.class);
        when(modelFactory.hasSlot(ModelSlotEnum.CHAT)).thenReturn(true);
        when(modelFactory.getModel(ModelSlotEnum.CHAT)).thenReturn(chatModel);

        DistributedStore distributedStore = Mockito.mock(DistributedStore.class);
        AgentStateStore stateStore = Mockito.mock(AgentStateStore.class);
        BaseStore baseStore = Mockito.mock(BaseStore.class);
        when(distributedStore.agentStateStore()).thenReturn(stateStore);
        when(distributedStore.baseStore()).thenReturn(baseStore);

        ObjectProvider<DistributedStore> distributedProvider = Mockito.mock(ObjectProvider.class);
        when(distributedProvider.getIfAvailable()).thenReturn(distributedStore);
        ObjectProvider<SharedUserMemoryStore> memoryStoreProvider = Mockito.mock(ObjectProvider.class);
        when(memoryStoreProvider.getIfAvailable()).thenReturn(null);

        HarnessAgentExecutor executor = new HarnessAgentExecutor(
                props, modelFactory, distributedProvider, memoryStoreProvider);

        HarnessRunSpec groupSpec = HarnessRunSpec.simple(
                AgentModeEnum.CHAT,
                ModelSlotEnum.CHAT,
                AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT,
                12,
                "[发言人: 群友#a3f9] 你好");

        // memoryEnabled == false 时严禁要求 sharedUserMemoryStore，应成功构建物理四禁群聊 Agent
        HarnessAgent groupAgent = executor.buildAgent(groupSpec, false);
        assertNotNull(groupAgent);
        groupAgent.close();

        // memoryEnabled == true 且缺少 sharedUserMemoryStore 时应快速失败
        assertThrows(IllegalStateException.class, () -> executor.buildAgent(groupSpec, true));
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

        TurnExecutionContext groupCtx = new TurnExecutionContext(
                900L, 99L, 1001L, "chat-99", AgentModeEnum.CHAT, null,
                "帮我总结一下", Collections.emptyList(), Collections.emptyList(),
                true, false, null, new AtomicBoolean(false),
                "group:feishu:oc_1", ChannelTypeEnum.FEISHU, ChannelChatScopeEnum.GROUP, true,
                "[发言人: 张三] ");

        handler.execute(groupCtx, null);

        ArgumentCaptor<HarnessRunSpec> specCaptor = ArgumentCaptor.forClass(HarnessRunSpec.class);
        verify(executor).execute(eq(groupCtx), specCaptor.capture(), any());
        assertEquals(AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT, specCaptor.getValue().systemPrompt());
        assertFalse(specCaptor.getValue().systemPrompt().contains("memory_save"));
        assertFalse(specCaptor.getValue().systemPrompt().contains("memory_search"));
        assertEquals("[发言人: 张三] 帮我总结一下", specCaptor.getValue().effectiveUserInput());
    }
}
