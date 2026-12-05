package com.mcc.webagent.manager;

import com.mcc.webagent.model.po.ChatMessagePO;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.DistributedStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AgentStateManager} 状态水位读取、无损 Fork 克隆/切片/跨模式清洗及编辑回滚单元测试。
 *
 * @author web-agent
 * @since 2026-11-28
 */
class AgentStateManagerTest {

    private AgentStateStore stateStore;
    private AgentStateManager manager;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        stateStore = Mockito.mock(AgentStateStore.class);
        DistributedStore distributedStore = Mockito.mock(DistributedStore.class);
        when(distributedStore.agentStateStore()).thenReturn(stateStore);
        ObjectProvider<DistributedStore> provider = Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(distributedStore);
        manager = new AgentStateManager(provider);
    }

    @Test
    void getContextSizeReturnsCountOrZeroWhenMissing() {
        AgentState state = AgentState.builder()
                .userId("1")
                .sessionId("chat-10")
                .context(List.of(userMsg("q1"), assistantMsg("a1")))
                .build();
        when(stateStore.get("1", "chat-10", "agent_state", AgentState.class))
                .thenReturn(Optional.of(state));
        when(stateStore.get("1", "chat-empty", "agent_state", AgentState.class))
                .thenReturn(Optional.empty());

        assertThat(manager.getContextSize(1L, "chat-10")).isEqualTo(2);
        assertThat(manager.getContextSize(1L, "chat-empty")).isZero();
    }

    @Test
    void cloneStatePreservesFullContextSlicesWithSummaryResetAndGuardsSecondaryTruncatedFork() {
        Msg toolAssistant = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .content(List.of(
                        TextBlock.builder().text("正在抓取参考网页").build(),
                        new ToolUseBlock("c1", "web_fetch", Map.of("url", "https://example.com"))))
                .build();
        Msg toolResult = Msg.builder()
                .role(MsgRole.TOOL)
                .content(List.of(ToolResultBlock.text("page content")))
                .build();
        AgentState source = AgentState.builder()
                .userId("1")
                .sessionId("chat-10")
                .summary("old-summary")
                .context(List.of(userMsg("q1"), toolAssistant, toolResult, assistantMsg("done")))
                .build();
        when(stateStore.get("1", "chat-10", "agent_state", AgentState.class))
                .thenReturn(Optional.of(source));

        // 1. 全量克隆（同模式 Fork 或 chat -> web_app / ppt 升级）：完整保留工具块与 summary
        manager.cloneState(1L, "chat-10", "chat-20", null, false, List.of());

        ArgumentCaptor<AgentState> fullCaptor = ArgumentCaptor.forClass(AgentState.class);
        verify(stateStore).save(eq("1"), eq("chat-20"), eq("agent_state"), fullCaptor.capture());
        AgentState fullSaved = fullCaptor.getValue();
        assertThat(fullSaved.getSummary()).isEqualTo("old-summary");
        assertThat(fullSaved.getContext()).hasSize(4);
        assertThat(fullSaved.getContext().get(1).hasContentBlocks(ToolUseBlock.class)).isTrue();

        // 2. 带精确水位的中途截断：切片至 sliceLimit 并清空过期 summary
        manager.cloneState(1L, "chat-10", "chat-21", 2, true, List.of());

        ArgumentCaptor<AgentState> slicedCaptor = ArgumentCaptor.forClass(AgentState.class);
        verify(stateStore).save(eq("1"), eq("chat-21"), eq("agent_state"), slicedCaptor.capture());
        AgentState slicedSaved = slicedCaptor.getValue();
        assertThat(slicedSaved.getSummary()).isNullOrEmpty();
        assertThat(slicedSaved.getContext()).hasSize(2);
        assertThat(slicedSaved.getContext().get(1).hasContentBlocks(ToolUseBlock.class)).isTrue();

        // 3. 二次分支在继承消息处中途截断（truncated=true 且 sliceLimit=null）：安全从 clonedMessages 重建，杜绝剧透后续对话
        manager.cloneState(
                1L, "chat-10", "chat-22", null, true,
                List.of(historyMsg("user", "仅保留第一问"), historyMsg("assistant", "仅保留第一答")));

        ArgumentCaptor<AgentState> secondaryCaptor = ArgumentCaptor.forClass(AgentState.class);
        verify(stateStore).save(eq("1"), eq("chat-22"), eq("agent_state"), secondaryCaptor.capture());
        AgentState secondarySaved = secondaryCaptor.getValue();
        assertThat(secondarySaved.getSummary()).isNullOrEmpty();
        assertThat(secondarySaved.getContext()).hasSize(2);
        assertThat(secondarySaved.getContext().get(0).getTextContent()).isEqualTo("仅保留第一问");
        assertThat(secondarySaved.getContext().get(1).getTextContent()).isEqualTo("仅保留第一答");
    }

    @Test
    void cloneStateRebuildsFromHistoryWhenSourceStateMissing() {
        when(stateStore.get("1", "chat-10", "agent_state", AgentState.class))
                .thenReturn(Optional.empty());
        ChatMessagePO m1 = historyMsg("user", "原始问题");
        ChatMessagePO m2 = historyMsg("assistant", "原始回答");

        manager.cloneState(1L, "chat-10", "chat-30", null, false, List.of(m1, m2));

        ArgumentCaptor<AgentState> captor = ArgumentCaptor.forClass(AgentState.class);
        verify(stateStore).save(eq("1"), eq("chat-30"), eq("agent_state"), captor.capture());
        assertThat(captor.getValue().getContext()).hasSize(2);
        assertThat(captor.getValue().getContext().get(0).getRole()).isEqualTo(MsgRole.USER);
        assertThat(captor.getValue().getContext().get(0).getTextContent()).isEqualTo("原始问题");
        assertThat(captor.getValue().getContext().get(1).getRole()).isEqualTo(MsgRole.ASSISTANT);
    }

    @Test
    void rewindStateBeforeLastTurnUsesWatermarkThenFallbackUserThenRebuild() {
        // 1. 优先使用 beforeContextSize 截断
        AgentState stateWithFour = AgentState.builder()
                .userId("1")
                .sessionId("chat-1")
                .summary("sum")
                .context(List.of(userMsg("q1"), assistantMsg("a1"), userMsg("q2"), assistantMsg("a2")))
                .build();
        when(stateStore.get("1", "chat-1", "agent_state", AgentState.class))
                .thenReturn(Optional.of(stateWithFour));

        manager.rewindStateBeforeLastTurn(1L, "chat-1", 2, List.of());

        ArgumentCaptor<AgentState> cap1 = ArgumentCaptor.forClass(AgentState.class);
        verify(stateStore).save(eq("1"), eq("chat-1"), eq("agent_state"), cap1.capture());
        assertThat(cap1.getValue().getSummary()).isEqualTo("sum");
        assertThat(cap1.getValue().getContext()).hasSize(2);

        // 2. 缺失 beforeContextSize 时反向定位最后一条 USER 消息截断
        when(stateStore.get("1", "chat-2", "agent_state", AgentState.class))
                .thenReturn(Optional.of(stateWithFour));
        manager.rewindStateBeforeLastTurn(1L, "chat-2", null, List.of());

        ArgumentCaptor<AgentState> cap2 = ArgumentCaptor.forClass(AgentState.class);
        verify(stateStore).save(eq("1"), eq("chat-2"), eq("agent_state"), cap2.capture());
        assertThat(cap2.getValue().getContext()).hasSize(2);
        assertThat(cap2.getValue().getContext().get(1).getTextContent()).isEqualTo("a1");

        // 3. 状态缺失时从 remainingMessages 重建
        when(stateStore.get("1", "chat-3", "agent_state", AgentState.class))
                .thenReturn(Optional.empty());
        manager.rewindStateBeforeLastTurn(1L, "chat-3", null,
                List.of(historyMsg("user", "保留问"), historyMsg("assistant", "保留答")));

        ArgumentCaptor<AgentState> cap3 = ArgumentCaptor.forClass(AgentState.class);
        verify(stateStore).save(eq("1"), eq("chat-3"), eq("agent_state"), cap3.capture());
        assertThat(cap3.getValue().getContext()).hasSize(2);
        assertThat(cap3.getValue().getContext().get(0).getTextContent()).isEqualTo("保留问");
    }

    @Test
    void stringAgentUserKeyOverloadsIsolateGroupStatesCompletely() {
        String groupKey = "group:qq_bot:grp-88";
        AgentState groupState = AgentState.builder()
                .userId(groupKey)
                .sessionId("chat-99")
                .context(List.of(userMsg("[发言人: 群友#a3f9] 你好"), assistantMsg("你好！")))
                .build();
        when(stateStore.get(groupKey, "chat-99", "agent_state", AgentState.class))
                .thenReturn(Optional.of(groupState));

        assertThat(manager.getContextSize(groupKey, "chat-99")).isEqualTo(2);

        manager.cloneState(groupKey, "chat-99", "chat-100", null, false, List.of());
        verify(stateStore).save(eq(groupKey), eq("chat-100"), eq("agent_state"), any(AgentState.class));

        manager.rewindStateBeforeLastTurn(groupKey, "chat-99", 0, List.of());
        verify(stateStore).save(eq(groupKey), eq("chat-99"), eq("agent_state"), any(AgentState.class));
    }

    @Test
    void appendSummaryNoteShouldMaintainStrictUserAssistantAlternation() {
        String groupKey = "group:qq_bot:g1";

        // 场景 A：空状态追加后应写入 [USER, ASSISTANT] 两条严格交替消息
        when(stateStore.get(groupKey, "chat-10", "agent_state", AgentState.class))
                .thenReturn(Optional.empty());
        manager.appendSummaryNote(groupKey, "chat-10", "产品Alice 已发布咖啡页 v1");

        ArgumentCaptor<AgentState> emptyCaptor = ArgumentCaptor.forClass(AgentState.class);
        verify(stateStore).save(eq(groupKey), eq("chat-10"), eq("agent_state"), emptyCaptor.capture());
        List<Msg> emptyCtx = emptyCaptor.getValue().getContext();
        assertThat(emptyCtx).hasSize(2);
        assertThat(emptyCtx.get(0).getRole()).isEqualTo(MsgRole.USER);
        assertThat(emptyCtx.get(0).getTextContent()).contains("[系统任务记录]").contains("产品Alice 已发布咖啡页 v1");
        assertThat(emptyCtx.get(1).getRole()).isEqualTo(MsgRole.ASSISTANT);
        assertThat(emptyCtx.get(1).getTextContent()).isNotBlank();

        // 场景 B：已有 [USER, ASSISTANT] 与 summary 时，追加后为 4 条交替消息且不破坏原 summary
        AgentState existing = AgentState.builder()
                .userId(groupKey)
                .sessionId("chat-11")
                .summary("existing-summary")
                .context(List.of(userMsg("第一问"), assistantMsg("第一答")))
                .build();
        when(stateStore.get(groupKey, "chat-11", "agent_state", AgentState.class))
                .thenReturn(Optional.of(existing));

        manager.appendSummaryNote(groupKey, "chat-11", "任务 #1 咖啡 PPT 已导出完成");

        ArgumentCaptor<AgentState> existingCaptor = ArgumentCaptor.forClass(AgentState.class);
        verify(stateStore).save(eq(groupKey), eq("chat-11"), eq("agent_state"), existingCaptor.capture());
        AgentState saved = existingCaptor.getValue();
        assertThat(saved.getSummary()).isEqualTo("existing-summary");
        assertThat(saved.getContext()).hasSize(4);
        assertThat(saved.getContext().get(0).getRole()).isEqualTo(MsgRole.USER);
        assertThat(saved.getContext().get(1).getRole()).isEqualTo(MsgRole.ASSISTANT);
        assertThat(saved.getContext().get(2).getRole()).isEqualTo(MsgRole.USER);
        assertThat(saved.getContext().get(2).getTextContent()).contains("任务 #1 咖啡 PPT 已导出完成");
        assertThat(saved.getContext().get(3).getRole()).isEqualTo(MsgRole.ASSISTANT);
    }

    private static Msg userMsg(String text) {
        return Msg.builder().role(MsgRole.USER).textContent(text).build();
    }

    private static Msg assistantMsg(String text) {
        return Msg.builder().role(MsgRole.ASSISTANT).textContent(text).build();
    }

    private static ChatMessagePO historyMsg(String role, String text) {
        ChatMessagePO po = new ChatMessagePO();
        po.setRole(role);
        po.setBlocks(List.of(Map.of("type", "text", "text", text)));
        po.setTextPreview(text);
        return po;
    }
}
