package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.model.NonThinkingModelDecorator;
import com.mcc.webagent.agent.tool.ChannelTaskInspectTool;
import com.mcc.webagent.agent.tool.WebFetchAgentTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.core.model.Model;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.remote.store.BaseStore;
import io.agentscope.harness.agent.memory.MemoryConfig;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.Optional;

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
                props, modelFactory, distributedStore, new SharedUserMemoryStore(baseStore), null, new WebFetchAgentTool());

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
        com.mcc.webagent.agent.tool.RenderInteractiveWidgetTool widgetTool =
                Mockito.mock(com.mcc.webagent.agent.tool.RenderInteractiveWidgetTool.class);
        ChatModeHandler handler = new ChatModeHandler(executor, inspectTool, widgetTool);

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
        assertEquals(ChatModeHandler.PROFILE_IM_GROUP, specCaptor.getValue().profileKey());
        assertTrue(specCaptor.getValue().disableLongTermMemory());
        assertFalse(specCaptor.getValue().systemPrompt().contains("memory_save"));
        assertFalse(specCaptor.getValue().systemPrompt().contains("memory_search"));
        assertEquals("[发言人: 张三] 帮我总结一下", specCaptor.getValue().effectiveUserInput());
    }

    @Test
    void shouldConfigureTokenBasedNonThinkingCompactionAndModeScopedMemoryFlush() {
        WebAgentProperties props = new WebAgentProperties();

        ModelFactory modelFactory = Mockito.mock(ModelFactory.class);
        Model compactModel = Mockito.mock(Model.class);
        Model memoryModel = Mockito.mock(Model.class);
        when(modelFactory.resolveFirstAvailable("compact", "memory", "chat"))
                .thenReturn(Optional.of(new ModelFactory.ResolvedModel(
                        ModelSlotEnum.COMPACT, "compact", "qwen3.8-flash", compactModel)));
        when(modelFactory.resolve(ModelSlotEnum.MEMORY))
                .thenReturn(new ModelFactory.ResolvedModel(
                        ModelSlotEnum.MEMORY, "memory", "qwen3.8-flash", memoryModel));

        DistributedStore distributedStore = Mockito.mock(DistributedStore.class);
        BaseStore baseStore = Mockito.mock(BaseStore.class);
        HarnessAgentExecutor executor = new HarnessAgentExecutor(
                props, modelFactory, distributedStore, new SharedUserMemoryStore(baseStore), null, new WebFetchAgentTool());

        HarnessRunSpec chatSpec = HarnessRunSpec.simple(AgentModeEnum.CHAT, ModelSlotEnum.CHAT, "sys", 12, "hi");
        HarnessRunSpec taskSpec = HarnessRunSpec.simple(AgentModeEnum.TASK, ModelSlotEnum.TASK, "sys", 80, "run");

        CompactionConfig chatCompaction = executor.buildCompactionConfig(chatSpec, true);
        assertEquals(0, chatCompaction.getTriggerMessages());
        assertEquals(700_000, chatCompaction.getTriggerTokens());
        assertEquals(24, chatCompaction.getKeepMessages());
        assertTrue(chatCompaction.isFlushBeforeCompact());
        assertTrue(chatCompaction.getModel() instanceof NonThinkingModelDecorator);
        assertEquals(compactModel, ((NonThinkingModelDecorator) chatCompaction.getModel()).getDelegate());

        CompactionConfig taskCompaction = executor.buildCompactionConfig(taskSpec, true);
        assertEquals(0, taskCompaction.getTriggerMessages());
        assertEquals(700_000, taskCompaction.getTriggerTokens());
        assertFalse(taskCompaction.isFlushBeforeCompact());
        assertTrue(taskCompaction.getModel() instanceof NonThinkingModelDecorator);

        MemoryConfig chatMemory = executor.buildMemoryConfig(chatSpec);
        assertEquals(MemoryConfig.FlushTrigger.throttled(Duration.ofMinutes(30L)), chatMemory.flushTrigger());
        assertTrue(chatMemory.model() instanceof NonThinkingModelDecorator);
        assertTrue(chatMemory.flushPrompt().contains("NO_REPLY"));

        MemoryConfig taskMemory = executor.buildMemoryConfig(taskSpec);
        assertEquals(MemoryConfig.FlushTrigger.never(), taskMemory.flushTrigger());
        assertTrue(taskMemory.model() instanceof NonThinkingModelDecorator);
    }

    @Test
    void shouldDeriveDynamic70PercentCompactionThresholdFromPrimaryModelContextWindow() {
        WebAgentProperties props = new WebAgentProperties();
        ModelFactory modelFactory = Mockito.mock(ModelFactory.class);
        Model smallModel = Mockito.mock(Model.class);
        Model compactModel = Mockito.mock(Model.class);

        when(modelFactory.resolveOptional(ModelSlotEnum.CHAT))
                .thenReturn(Optional.of(new ModelFactory.ResolvedModel(
                        ModelSlotEnum.CHAT, "chat", "deepseek-v4-128k", smallModel, 128_000)));
        when(modelFactory.resolveOptional(ModelSlotEnum.TASK))
                .thenReturn(Optional.of(new ModelFactory.ResolvedModel(
                        ModelSlotEnum.TASK, "task", "claude-200k", smallModel, 200_000)));
        when(modelFactory.resolveFirstAvailable("compact", "memory", "chat"))
                .thenReturn(Optional.of(new ModelFactory.ResolvedModel(
                        ModelSlotEnum.COMPACT, "compact", "qwen3.8-flash", compactModel, 1_000_000)));

        DistributedStore distributedStore = Mockito.mock(DistributedStore.class);
        BaseStore baseStore = Mockito.mock(BaseStore.class);
        HarnessAgentExecutor executor = new HarnessAgentExecutor(
                props, modelFactory, distributedStore, new SharedUserMemoryStore(baseStore), null, new WebFetchAgentTool());

        HarnessRunSpec chatSpec = HarnessRunSpec.simple(AgentModeEnum.CHAT, ModelSlotEnum.CHAT, "sys", 12, "hi");
        HarnessRunSpec taskSpec = HarnessRunSpec.simple(AgentModeEnum.TASK, ModelSlotEnum.TASK, "sys", 80, "run");

        CompactionConfig chatCompaction = executor.buildCompactionConfig(chatSpec, true);
        assertEquals(89_600, chatCompaction.getTriggerTokens());

        CompactionConfig taskCompaction = executor.buildCompactionConfig(taskSpec, true);
        assertEquals(140_000, taskCompaction.getTriggerTokens());
    }
}
