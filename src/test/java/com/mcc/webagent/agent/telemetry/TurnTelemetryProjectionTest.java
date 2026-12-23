package com.mcc.webagent.agent.telemetry;

import com.mcc.webagent.model.dto.TurnTelemetryDTO;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.ModelCallStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.model.ChatUsage;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TurnTelemetryProjection} 确定性纯事件折叠单元测试（零 {@code Thread.sleep}）：
 * 验证 LLM/TTFT/TPS 采样门槛、并行工具墙钟并集 {@code toolMs}、子集四桶拆分、
 * Compaction 上下文回落、中断收尾 {@code close()} 以及 PPT 辅助调用隔离。
 *
 * @author web-agent
 * @since 2026-12-23
 */
class TurnTelemetryProjectionTest {

    @Test
    void foldsMultiStepLlmTtftTpsParallelToolWallClockUnionAndCompactionContextDrop() {
        Instant base = Instant.parse("2026-12-23T08:00:00.000Z");
        TurnTelemetryProjection proj = new TurnTelemetryProjection(1_000_000, Clock.fixed(base, ZoneOffset.UTC));

        // Step 1: 模型思考 + 多帧流式输出（满足 >=50ms 且 >=2 delta 帧，纳入 TPS 采样）
        ModelCallStartEvent s1 = (ModelCallStartEvent) new ModelCallStartEvent("e1", base.toString(), "r1")
                .withMetadataEntry(RequestContextSnapshot.METADATA_KEY,
                        new RequestContextSnapshot("qwen4-max", 1_000_000, new ContextBreakdown(8_700, 9_900, 71_700))
                                .toMetadataMap());
        assertThat(proj.apply(s1)).isFalse();
        assertThat(proj.apply(new ThinkingBlockDeltaEvent("e2", base.plusMillis(400).toString(), "r1", "th1", "先检索"))).isFalse();
        assertThat(proj.apply(new TextBlockDeltaEvent("e3", base.plusMillis(1_000).toString(), "r1", "tx1", "正在调用工具"))).isFalse();
        assertThat(proj.apply(new ToolCallStartEvent("e4", base.plusMillis(1_400).toString(), "r1", "c1", "read_file"))).isFalse();

        ChatUsage u1 = ChatUsage.builder()
                .inputTokens(90_400)
                .outputTokens(200)
                .cachedTokens(80_000)
                .cacheCreationTokens(400)
                .reasoningTokens(60)
                .time(1.4d)
                .build();
        assertThat(proj.apply(new ModelCallEndEvent("e5", base.plusMillis(1_400).toString(), "r1", u1))).isTrue();

        assertThat(proj.toTelemetryDto().getContextTokens()).isEqualTo(90_400);
        assertThat(proj.llmMs()).isEqualTo(1_400L);
        assertThat(proj.ttftMs()).isEqualTo(400L);
        assertThat(proj.ttftSteps()).isEqualTo(1);
        assertThat(proj.decodeMs()).isEqualTo(1_000L);
        assertThat(proj.decodeTokens()).isEqualTo(200);

        // 并行 3 个工具同时在 [2000ms .. 4000ms] 执行：墙钟并集应严格等于 2000ms（而非 3 * 2000 = 6000ms）
        assertThat(proj.apply(new ToolResultStartEvent("e6", base.plusMillis(2_000).toString(), "r1", "c1", "read_file"))).isFalse();
        assertThat(proj.apply(new ToolResultStartEvent("e7", base.plusMillis(2_100).toString(), "r1", "c2", "grep_files"))).isFalse();
        assertThat(proj.apply(new ToolResultStartEvent("e8", base.plusMillis(2_200).toString(), "r1", "c3", "list_files"))).isFalse();
        assertThat(proj.apply(new ToolResultEndEvent("e9", base.plusMillis(3_000).toString(), "r1", "c1", "read_file", ToolResultState.SUCCESS))).isFalse();
        assertThat(proj.apply(new ToolResultEndEvent("e10", base.plusMillis(3_500).toString(), "r1", "c2", "grep_files", ToolResultState.SUCCESS))).isFalse();
        assertThat(proj.apply(new ToolResultEndEvent("e11", base.plusMillis(4_000).toString(), "r1", "c3", "list_files", ToolResultState.SUCCESS))).isTrue();
        assertThat(proj.toolMs()).isEqualTo(2_000L);

        // Step 2: Compaction 触发后上下文回落至 22,000；且模拟单帧短回复（1 delta + 5ms decode），不应污染 TPS！
        ModelCallStartEvent s2 = (ModelCallStartEvent) new ModelCallStartEvent("e12", base.plusMillis(4_100).toString(), "r2")
                .withMetadataEntry(RequestContextSnapshot.METADATA_KEY,
                        new RequestContextSnapshot("qwen4-max", 1_000_000, new ContextBreakdown(8_700, 9_900, 3_400))
                                .toMetadataMap());
        proj.apply(s2);
        proj.apply(new TextBlockDeltaEvent("e13", base.plusMillis(4_600).toString(), "r2", "tx2", "短回复"));
        ChatUsage u2 = ChatUsage.builder()
                .inputTokens(22_000)
                .outputTokens(150)
                .cachedTokens(20_000)
                .cacheCreationTokens(0)
                .reasoningTokens(0)
                .time(0.505d)
                .build();
        proj.apply(new ModelCallEndEvent("e14", base.plusMillis(4_605).toString(), "r2", u2));

        // 验证 Step 2 被 TPS 采样门槛过滤（decodeMs/decodeTokens 保持 Step 1 的 1000ms/200）
        assertThat(proj.decodeMs()).isEqualTo(1_000L);
        assertThat(proj.decodeTokens()).isEqualTo(200);
        // 但 Step 2 正常计入 steps / llmMs / ttft / tokens / 最新压缩后上下文水位
        assertThat(proj.stepCount()).isEqualTo(2);
        assertThat(proj.llmMs()).isEqualTo(1_905L);
        assertThat(proj.ttftMs()).isEqualTo(900L);
        assertThat(proj.ttftSteps()).isEqualTo(2);
        assertThat(proj.totalPromptTokens()).isEqualTo(112_400);
        assertThat(proj.totalCompletionTokens()).isEqualTo(350);
        assertThat(proj.cachedTokens()).isEqualTo(100_000);
        assertThat(proj.cacheCreationTokens()).isEqualTo(400);
        assertThat(proj.reasoningTokens()).isEqualTo(60);

        // 数学不等式：llmMs + toolMs <= elapsedMs (1905 + 2000 = 3905 <= 4605)
        assertThat(proj.llmMs() + proj.toolMs()).isLessThanOrEqualTo(4_605L);

        // 校验落库强类型 DTO 与 SSE 帧结构
        TurnTelemetryDTO dto = proj.toTelemetryDto();
        assertThat(dto.getContextTokens()).isEqualTo(22_000);
        assertThat(dto.getContextWindow()).isEqualTo(1_000_000);
        assertThat(dto.getContextBreakdown().getMessageTokens()).isEqualTo(3_400);

        Map<String, Object> frame = proj.toUsageFrameData(4_605L);
        assertThat(frame).containsEntry("promptTokens", 112_400)
                .containsEntry("completionTokens", 350)
                .containsEntry("cachedTokens", 100_000)
                .containsEntry("cacheCreationTokens", 400)
                .containsEntry("reasoningTokens", 60);
    }

    @Test
    void clampsProviderSubsetTokensSettlesInterruptedCloseAndIsolatesAuxiliaryPptCalls() {
        Instant base = Instant.parse("2026-12-23T09:00:00.000Z");
        TurnTelemetryProjection proj = new TurnTelemetryProjection(128_000, Clock.fixed(base, ZoneOffset.UTC));

        // 模拟供应商异常上报 cached > input 或 reasoning > output 时安全钳位，防止负未缓存输入
        proj.apply(new ModelCallStartEvent("e1", base.toString(), "r1"));
        proj.apply(new TextBlockDeltaEvent("e2", base.plusMillis(200).toString(), "r1", "b1", "a"));
        proj.apply(new TextBlockDeltaEvent("e3", base.plusMillis(500).toString(), "r1", "b1", "b"));
        ChatUsage malformed = ChatUsage.builder()
                .inputTokens(100)
                .outputTokens(50)
                .cachedTokens(120)
                .cacheCreationTokens(30)
                .reasoningTokens(80)
                .build();
        proj.apply(new ModelCallEndEvent("e4", base.plusMillis(500).toString(), "r1", malformed));

        assertThat(proj.cachedTokens()).isEqualTo(100);
        assertThat(proj.cacheCreationTokens()).isZero();
        assertThat(proj.reasoningTokens()).isEqualTo(50);
        assertThat(proj.toTelemetryDto().getContextTokens()).isEqualTo(100);

        // 辅助 PPT 调用：累加 Token、步数与有效 TPS，绝不增加 llmMs 也绝不覆盖主上下文
        proj.recordAuxiliaryCall(
                ChatUsage.builder().inputTokens(5_000).outputTokens(1_000).cachedTokens(4_000).build(),
                150L,
                2_000L,
                10);
        assertThat(proj.totalPromptTokens()).isEqualTo(5_100);
        assertThat(proj.totalCompletionTokens()).isEqualTo(1_050);
        assertThat(proj.stepCount()).isEqualTo(2);
        assertThat(proj.llmMs()).isEqualTo(500L);
        assertThat(proj.decodeMs()).isEqualTo(2_300L);
        assertThat(proj.decodeTokens()).isEqualTo(1_050);
        assertThat(proj.toTelemetryDto().getContextTokens()).isEqualTo(100);

        // 模拟工具执行中途被用户停止：close() 应截断结算活跃工具窗口并阻断后续推帧
        proj.apply(new ToolResultStartEvent("e5", base.plusMillis(600).toString(), "r1", "exec-9", "execute"));
        proj.close(base.plusMillis(1_600).toEpochMilli());
        assertThat(proj.isClosed()).isTrue();
        assertThat(proj.toolMs()).isEqualTo(1_000L);
    }
}
