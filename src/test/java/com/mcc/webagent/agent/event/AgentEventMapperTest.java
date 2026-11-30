package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.model.ChatUsage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AgentEventMapper} 事件帧映射、分槽位用量统计与消息块聚合单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class AgentEventMapperTest {

    private record CapturedFrame(int seq, SseEventTypeEnum type, Map<String, Object> data) {
    }

    @Test
    void mapsEventsWithSourceUsageBreakdownAndArtifactBlocks() {
        List<CapturedFrame> emitted = new ArrayList<>(8);
        AtomicInteger seq = new AtomicInteger(0);
        TurnEventPublisher publisher = (turnId, type, data) -> {
            int s = seq.incrementAndGet();
            emitted.add(new CapturedFrame(s, type, data));
            return s;
        };

        AgentEventMapper mapper = new AgentEventMapper(101L, publisher, null);

        mapper.handleAgentEvent(
                new ThinkingBlockDeltaEvent("r1", "b1", "正在设计页面结构..."),
                EventSourceEnum.MAIN,
                ModelSlotEnum.CHAT);
        mapper.handleAgentEvent(
                new ToolCallStartEvent("r1", "c1", "execute"),
                EventSourceEnum.WEB_BUILDER,
                ModelSlotEnum.BUILDER);
        mapper.registerToolArgs(EventSourceEnum.WEB_BUILDER, "c1", "execute", Map.of("cmd", "pnpm run build"));
        mapper.handleAgentEvent(
                new ToolCallEndEvent("r1", "c1", "execute"),
                EventSourceEnum.WEB_BUILDER,
                ModelSlotEnum.BUILDER);
        mapper.handleAgentEvent(
                new ToolResultTextDeltaEvent("r1", "c1", "execute", "vite build succeeded in 1.2s"),
                EventSourceEnum.WEB_BUILDER,
                ModelSlotEnum.BUILDER);
        mapper.handleAgentEvent(
                new ToolResultEndEvent("r1", "c1", "execute", ToolResultState.SUCCESS),
                EventSourceEnum.WEB_BUILDER,
                ModelSlotEnum.BUILDER);
        mapper.handleAgentEvent(
                new ModelCallEndEvent("r1", new ChatUsage(200, 50, 1.0)),
                EventSourceEnum.MAIN,
                ModelSlotEnum.CHAT);
        mapper.handleAgentEvent(
                new ModelCallEndEvent("r2", new ChatUsage(800, 150, 2.0)),
                EventSourceEnum.WEB_BUILDER,
                ModelSlotEnum.BUILDER);
        mapper.emitArtifactUpdate(
                42L,
                ArtifactKindEnum.WEB_APP,
                ArtifactStatusEnum.READY,
                "咖啡馆官网",
                15L,
                1,
                "/sites-preview/7/15/v1/",
                null,
                Map.of("siteId", 15L, "canPublish", true));
        mapper.handleAgentEvent(
                new TextBlockDeltaEvent("r1", "t1", "应用已构建完成！"),
                EventSourceEnum.MAIN,
                ModelSlotEnum.CHAT);

        assertThat(emitted).extracting(CapturedFrame::type).containsExactly(
                SseEventTypeEnum.THINKING_DELTA,
                SseEventTypeEnum.TOOL_START,
                SseEventTypeEnum.TOOL_RESULT,
                SseEventTypeEnum.ARTIFACT_UPDATE,
                SseEventTypeEnum.TEXT_DELTA);

        // 校验工具调用来源与输出结果
        assertThat(emitted.get(1).data())
                .containsEntry("source", EventSourceEnum.WEB_BUILDER.getCode())
                .containsEntry("name", "execute");
        assertThat(String.valueOf(emitted.get(2).data().get("tail"))).contains("vite build succeeded");

        // 校验 chat / builder 双槽位 Token 拆分聚合
        Map<String, Object> usageData = mapper.usageAccumulator().toUsageFrameData(1500L);
        assertThat(usageData.get("promptTokens")).isEqualTo(1000);
        assertThat(usageData.get("completionTokens")).isEqualTo(200);
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Integer>> detail = (Map<String, Map<String, Integer>>) usageData.get("detail");
        assertThat(detail.get(ModelSlotEnum.CHAT.getCode())).containsEntry("prompt", 200).containsEntry("completion", 50);
        assertThat(detail.get(ModelSlotEnum.BUILDER.getCode()))
                .containsEntry("prompt", 800)
                .containsEntry("completion", 150);

        // 校验持久化消息块包含完整产物卡片字段，保证刷新还原
        assertThat(mapper.snapshotBlocks())
                .anySatisfy(b -> {
                    assertThat(b.get("type")).isEqualTo(MessageBlockTypeEnum.ARTIFACT.getCode());
                    assertThat(b.get("kind")).isEqualTo(ArtifactKindEnum.WEB_APP.getCode());
                    assertThat(b.get("siteId")).isEqualTo(15L);
                    assertThat(b.get("version")).isEqualTo(1);
                    assertThat(b.get("previewUrl")).isEqualTo("/sites-preview/7/15/v1/");
                });
    }

    @Test
    void persistsOutlineStageAndReplacesSameArtifactIdInPlaceAndAccumulatesUsageAcrossVirtualThreads() throws Exception {
        List<CapturedFrame> emitted = new ArrayList<>();
        AtomicInteger seq = new AtomicInteger(0);
        TurnEventPublisher publisher = (turnId, type, data) -> {
            int s = seq.incrementAndGet();
            emitted.add(new CapturedFrame(s, type, data));
            return s;
        };

        AgentEventMapper mapper = new AgentEventMapper(202L, publisher, null);
        mapper.emitArtifactUpdate(
                99L, ArtifactKindEnum.PPT, ArtifactStatusEnum.GENERATING, "大纲标题",
                null, 1, null, null, Map.of("stage", "outline", "deckId", 10L));
        assertThat(mapper.snapshotBlocks()).hasSize(1);
        assertThat(mapper.snapshotBlocks().get(0)).containsEntry("artifactId", 99L).containsEntry("status", "generating");

        // 同 artifactId 终态 READY 应原地替换，不产生重复卡片
        mapper.emitArtifactUpdate(
                99L, ArtifactKindEnum.PPT, ArtifactStatusEnum.READY, "最终标题",
                null, 2, null, "/api/artifacts/99/download", Map.of("stage", "ready", "deckId", 10L));
        assertThat(mapper.snapshotBlocks()).hasSize(1);
        assertThat(mapper.snapshotBlocks().get(0))
                .containsEntry("artifactId", 99L)
                .containsEntry("status", "ready")
                .containsEntry("title", "最终标题")
                .containsEntry("downloadUrl", "/api/artifacts/99/download");

        // 多虚拟线程并发累加 PPT 槽位 Token
        int threads = 32;
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> mapper.usageAccumulator().add(ModelSlotEnum.PPT, 100, 50)));
            }
            for (var f : futures) {
                f.get();
            }
        }
        assertThat(mapper.usageAccumulator().totalPromptTokens()).isEqualTo(threads * 100);
        assertThat(mapper.usageAccumulator().totalCompletionTokens()).isEqualTo(threads * 50);
    }

    @Test
    void mergesContiguousTextBlocksAndDeduplicatesToolStartWithAuditCallback() {
        List<CapturedFrame> emitted = new ArrayList<>();
        AtomicInteger seq = new AtomicInteger(0);
        TurnEventPublisher publisher = (turnId, type, data) -> {
            int s = seq.incrementAndGet();
            emitted.add(new CapturedFrame(s, type, data));
            return s;
        };

        List<String> audited = new ArrayList<>();
        ToolAuditCallback audit = (source, callId, toolName, args, status, outputChars, offloaded, exitCode, costMs, err) ->
                audited.add(source + ":" + callId + ":" + toolName + ":" + args.get("url") + ":" + outputChars + ":" + offloaded);

        AgentEventMapper mapper = new AgentEventMapper(303L, publisher, audit);
        mapper.emitTextDelta(EventSourceEnum.MAIN.getCode(), "第一段");
        mapper.emitTextDelta(EventSourceEnum.MAIN.getCode(), "第二段");
        mapper.registerToolArgs(EventSourceEnum.MAIN, "call-9", "web_fetch", Map.of("url", "https://example.com"));
        mapper.handleAgentEvent(new ToolCallEndEvent("r1", "call-9", "web_fetch"), EventSourceEnum.MAIN, ModelSlotEnum.CHAT);
        mapper.handleAgentEvent(new ToolResultTextDeltaEvent("r1", "call-9", "web_fetch", "x".repeat(2500)),
                EventSourceEnum.MAIN, ModelSlotEnum.CHAT);
        mapper.handleAgentEvent(new ToolResultEndEvent("r1", "call-9", "web_fetch", ToolResultState.SUCCESS),
                EventSourceEnum.MAIN, ModelSlotEnum.CHAT);

        assertThat(mapper.toolCallCount()).isEqualTo(1);
        assertThat(emitted).filteredOn(f -> f.type() == SseEventTypeEnum.TOOL_START).hasSize(1);
        assertThat(mapper.snapshotBlocks()).hasSize(2);
        assertThat(mapper.snapshotBlocks().get(0))
                .containsEntry("type", MessageBlockTypeEnum.TEXT.getCode())
                .containsEntry("text", "第一段第二段");
        assertThat(mapper.snapshotBlocks().get(1))
                .containsEntry("type", MessageBlockTypeEnum.TOOL_CALL.getCode())
                .containsEntry("status", "success");
        assertThat(mapper.textPreview()).isEqualTo("第一段第二段");
        assertThat(audited).containsExactly("main:call-9:web_fetch:https://example.com:2500:true");
    }
}
