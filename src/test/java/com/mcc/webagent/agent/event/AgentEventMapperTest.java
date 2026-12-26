package com.mcc.webagent.agent.event;

import com.fasterxml.jackson.core.type.TypeReference;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.util.JsonUtils;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.ModelCallStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.model.ChatUsage;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AgentEventMapper} 单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class AgentEventMapperTest {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    @Getter
    @AllArgsConstructor
    private static final class CapturedFrame {
        private final int seq;
        private final SseEventTypeEnum type;
        private final Map<String, Object> data;
    }

    private static TurnEventPublisher capturingPublisher(List<CapturedFrame> target) {
        AtomicInteger seq = new AtomicInteger(0);
        return (turnId, type, data) -> {
            int s = seq.incrementAndGet();
            target.add(new CapturedFrame(s, type, JsonUtils.convertValue(data, MAP_TYPE)));
            return s;
        };
    }

    @Test
    void mapsEventsEmitsLiveUsageFramesAndPersistsArtifactBlocks() {
        List<CapturedFrame> emitted = new ArrayList<>(12);
        AgentEventMapper mapper = new AgentEventMapper(101L, capturingPublisher(emitted), null);

        mapper.handleAgentEvent(new ThinkingBlockDeltaEvent("r1", "b1", "正在设计页面结构..."), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ToolCallStartEvent("r1", "c1", "execute"), EventSourceEnum.MAIN);
        mapper.registerToolArgs(EventSourceEnum.MAIN, "c1", "execute", Map.of("cmd", "pnpm run build"));
        mapper.handleAgentEvent(new ToolCallEndEvent("r1", "c1", "execute"), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ToolResultStartEvent("r1", "c1", "execute"), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(
                new ToolResultTextDeltaEvent("r1", "c1", "execute", "Exit code: 0\nvite build succeeded in 1.2s"),
                EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ToolResultEndEvent("r1", "c1", "execute", ToolResultState.SUCCESS), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ModelCallEndEvent("r1", new ChatUsage(200, 50, 1.0)), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ModelCallEndEvent("r2", new ChatUsage(800, 150, 2.0)), EventSourceEnum.MAIN);
        mapper.emitArtifactUpdate(
                42L, ArtifactKindEnum.WEB_APP, ArtifactStatusEnum.READY, "咖啡馆官网",
                15L, 1, "/sites-preview/7/15/v1/", null, Map.of("siteId", 15L, "canPublish", true));
        mapper.handleAgentEvent(new TextBlockDeltaEvent("r1", "t1", "应用已构建完成！"), EventSourceEnum.MAIN);

        assertThat(emitted).extracting(CapturedFrame::getType).containsExactly(
                SseEventTypeEnum.THINKING_DELTA,
                SseEventTypeEnum.TOOL_START,
                SseEventTypeEnum.TOOL_RESULT,
                SseEventTypeEnum.USAGE,
                SseEventTypeEnum.USAGE,
                SseEventTypeEnum.USAGE,
                SseEventTypeEnum.ARTIFACT_UPDATE,
                SseEventTypeEnum.TEXT_DELTA);

        assertThat(emitted.get(1).getData())
                .containsEntry("source", EventSourceEnum.MAIN.getCode())
                .containsEntry("name", "execute");
        assertThat(emitted.get(2).getData()).containsEntry("exitCode", 0);
        assertThat(String.valueOf(emitted.get(2).getData().get("tail"))).contains("vite build succeeded");

        Map<String, Object> usageData = mapper.getTelemetry().toUsageFrameData(1500L);
        assertThat(usageData.get("promptTokens")).isEqualTo(1000);
        assertThat(usageData.get("completionTokens")).isEqualTo(200);
        @SuppressWarnings("unchecked")
        Map<String, Object> turnStats = (Map<String, Object>) usageData.get("turnStats");
        assertThat(turnStats.get("steps")).isEqualTo(2);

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
    void persistsOutlineStageReplacesSameArtifactIdAndAccumulatesAuxiliaryUsageAcrossVirtualThreads() throws Exception {
        List<CapturedFrame> emitted = new ArrayList<>();
        AgentEventMapper mapper = new AgentEventMapper(202L, capturingPublisher(emitted), null);
        mapper.emitArtifactUpdate(
                99L, ArtifactKindEnum.PPT, ArtifactStatusEnum.GENERATING, "大纲标题",
                null, 1, null, null, Map.of("stage", "outline", "deckId", 10L));
        assertThat(mapper.snapshotBlocks()).hasSize(1);
        assertThat(mapper.snapshotBlocks().get(0)).containsEntry("artifactId", 99L).containsEntry("status", "generating");

        mapper.emitArtifactUpdate(
                99L, ArtifactKindEnum.PPT, ArtifactStatusEnum.READY, "最终标题",
                null, 2, null, "/api/artifacts/99/download", Map.of("stage", "ready", "deckId", 10L));
        assertThat(mapper.snapshotBlocks()).hasSize(1);
        assertThat(mapper.snapshotBlocks().get(0))
                .containsEntry("artifactId", 99L)
                .containsEntry("status", "ready")
                .containsEntry("title", "最终标题")
                .containsEntry("downloadUrl", "/api/artifacts/99/download");

        int threads = 32;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> mapper.getTelemetry().recordAuxiliaryCall(
                        new ChatUsage(100, 50, 0.5), 100L, 400L, 5)));
            }
            for (var f : futures) {
                f.get();
            }
        }
        assertThat(mapper.getTelemetry().totalPromptTokens()).isEqualTo(threads * 100);
        assertThat(mapper.getTelemetry().totalCompletionTokens()).isEqualTo(threads * 50);
        assertThat(mapper.getTelemetry().stepCount()).isEqualTo(threads);
        assertThat(mapper.getTelemetry().llmMs()).isZero();
        assertThat(mapper.getTelemetry().toTelemetryDto().getContextTokens()).isNull();
    }

    @Test
    void excludesLlmArgumentGenerationTimeFromToolCostMsAndExtractsExecuteExitCodeOnly() {
        List<CapturedFrame> emitted = new ArrayList<>();
        List<String> audited = new ArrayList<>();
        ToolAuditCallback audit = (source, callId, toolName, args, status, outputChars, offloaded, exitCode, costMs, err) ->
                audited.add(callId + ":" + toolName + ":" + exitCode + ":" + costMs);

        AgentEventMapper mapper = new AgentEventMapper(303L, capturingPublisher(emitted), audit);

        Instant t0 = Instant.parse("2026-12-23T08:00:00.000Z");
        Instant t10 = Instant.parse("2026-12-23T08:00:10.000Z");
        Instant t11_2 = Instant.parse("2026-12-23T08:00:11.200Z");

        mapper.handleAgentEvent(new ModelCallStartEvent("e0", t0.toString(), "r1"), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ToolCallStartEvent("e1", t0.toString(), "r1", "exec-1", "execute"), EventSourceEnum.MAIN);
        mapper.registerToolArgs(EventSourceEnum.MAIN, "exec-1", "execute", Map.of("command", "npm test"));
        mapper.handleAgentEvent(new ToolCallEndEvent("e2", t10.toString(), "r1", "exec-1", "execute"), EventSourceEnum.MAIN);

        mapper.handleAgentEvent(new ToolResultStartEvent("e3", t10.toString(), "r1", "exec-1", "execute"), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ToolResultTextDeltaEvent("r1", "exec-1", "execute", "Exit code: 2\nFAIL test"), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ToolResultEndEvent("e4", t11_2.toString(), "r1", "exec-1", "execute", ToolResultState.ERROR), EventSourceEnum.MAIN);

        mapper.handleAgentEvent(new ToolResultStartEvent("e5", t10.toString(), "r1", "fetch-1", "web_fetch"), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ToolResultTextDeltaEvent("r1", "fetch-1", "web_fetch", "Exit code: 1\n" + "x".repeat(2500)), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ToolResultEndEvent("e6", t11_2.toString(), "r1", "fetch-1", "web_fetch", ToolResultState.SUCCESS), EventSourceEnum.MAIN);

        assertThat(audited).containsExactly(
                "exec-1:execute:2:1200",
                "fetch-1:web_fetch:null:1200");
    }

    @Test
    void mergesContiguousTextBlocksAndDeduplicatesToolStartWithAuditCallback() {
        List<CapturedFrame> emitted = new ArrayList<>();
        List<String> audited = new ArrayList<>();
        ToolAuditCallback audit = (source, callId, toolName, args, status, outputChars, offloaded, exitCode, costMs, err) ->
                audited.add(source + ":" + callId + ":" + toolName + ":" + args.get("url") + ":" + outputChars + ":" + offloaded);

        AgentEventMapper mapper = new AgentEventMapper(304L, capturingPublisher(emitted), audit);
        mapper.emitTextDelta(EventSourceEnum.MAIN.getCode(), "第一段");
        mapper.emitTextDelta(EventSourceEnum.MAIN.getCode(), "第二段");
        mapper.registerToolArgs(EventSourceEnum.MAIN, "call-9", "web_fetch", Map.of("url", "https://example.com"));
        mapper.handleAgentEvent(new ToolCallEndEvent("r1", "call-9", "web_fetch"), EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ToolResultTextDeltaEvent("r1", "call-9", "web_fetch", "x".repeat(2500)),
                EventSourceEnum.MAIN);
        mapper.handleAgentEvent(new ToolResultEndEvent("r1", "call-9", "web_fetch", ToolResultState.SUCCESS),
                EventSourceEnum.MAIN);

        assertThat(emitted).filteredOn(f -> f.getType() == SseEventTypeEnum.TOOL_START).hasSize(1);
        assertThat(mapper.snapshotBlocks()).hasSize(2);
        assertThat(mapper.snapshotBlocks().get(0))
                .containsEntry("type", MessageBlockTypeEnum.TEXT.getCode())
                .containsEntry("text", "第一段第二段");
        assertThat(mapper.snapshotBlocks().get(1))
                .containsEntry("type", MessageBlockTypeEnum.TOOL_CALL.getCode())
                .containsEntry("status", "success");
        assertThat(mapper.getTextPreview()).isEqualTo("第一段第二段");
        assertThat(audited).containsExactly("main:call-9:web_fetch:https://example.com:2500:true");
    }

    @Test
    void streamsInteractiveWidgetDeltasAndReusesArtifactIdOnReady() {
        List<CapturedFrame> emitted = new ArrayList<>();
        AtomicLong clock = new AtomicLong(1_000L);
        Clock fakeClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(clock.get());
            }
        };

        AgentEventMapper mapper = new AgentEventMapper(404L, capturingPublisher(emitted), null, 1_000_000, 1_000L, fakeClock);
        mapper.handleAgentEvent(new ToolCallStartEvent("r1", "w-call-1", "render_interactive_widget"), EventSourceEnum.MAIN);

        clock.addAndGet(150L);
        mapper.handleAgentEvent(
                new ToolCallDeltaEvent("r1", "w-call-1", "render_interactive_widget",
                        "{\"title\":\"英语单词卡\",\"heightHint\":420,\"code\":\"<style>.card{color:red}</style>"),
                EventSourceEnum.MAIN);

        clock.addAndGet(150L);
        mapper.handleAgentEvent(
                new ToolCallDeltaEvent("r1", "w-call-1", "",
                        "<div class=\\\"card\\\"><h3>refactor</h3><p>" + "说明文字".repeat(20) + "</p></div>\"}"),
                EventSourceEnum.MAIN);

        mapper.handleAgentEvent(new ToolCallEndEvent("r1", "w-call-1", "render_interactive_widget"), EventSourceEnum.MAIN);

        List<CapturedFrame> artifactFrames = emitted.stream()
                .filter(f -> f.getType() == SseEventTypeEnum.ARTIFACT_UPDATE)
                .toList();
        assertThat(artifactFrames.size()).isGreaterThanOrEqualTo(3);

        Number streamingIdNum = (Number) artifactFrames.get(0).getData().get("artifactId");
        long streamingId = streamingIdNum.longValue();
        assertThat(streamingId).isPositive();
        assertThat(artifactFrames).allSatisfy(f -> {
            assertThat(((Number) f.getData().get("artifactId")).longValue()).isEqualTo(streamingId);
            assertThat(f.getData().get("kind")).isEqualTo(ArtifactKindEnum.INLINE_WIDGET.getCode());
            assertThat(f.getData().get("status")).isEqualTo(ArtifactStatusEnum.GENERATING.getStreamCode());
        });
        @SuppressWarnings("unchecked")
        Map<String, Object> lastMeta = (Map<String, Object>) artifactFrames.get(artifactFrames.size() - 1).getData().get("meta");
        assertThat(String.valueOf(lastMeta.get("code"))).contains("<div class=\"card\"><h3>refactor</h3>");
        assertThat(lastMeta.get("heightHint")).isEqualTo(420);

        assertThat(mapper.snapshotBlocks())
                .noneMatch(b -> ArtifactKindEnum.INLINE_WIDGET.getCode().equals(b.get("kind")));

        long claimedId = mapper.claimWidgetArtifactId("w-call-1");
        assertThat(claimedId).isEqualTo(streamingId);
        mapper.emitArtifactUpdate(
                claimedId, ArtifactKindEnum.INLINE_WIDGET, ArtifactStatusEnum.READY, "英语单词卡",
                null, null, null, null, Map.of("widgetType", "html", "heightHint", 420, "code", "<div class=\"card\">done</div>"));
        assertThat(mapper.snapshotBlocks())
                .filteredOn(b -> ArtifactKindEnum.INLINE_WIDGET.getCode().equals(b.get("kind")))
                .hasSize(1)
                .first()
                .satisfies(b -> {
                    assertThat(b.get("artifactId")).isEqualTo(streamingId);
                    assertThat(b.get("status")).isEqualTo(ArtifactStatusEnum.READY.getStreamCode());
                });
    }
}
