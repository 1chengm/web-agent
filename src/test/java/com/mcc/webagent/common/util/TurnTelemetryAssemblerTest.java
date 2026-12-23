package com.mcc.webagent.common.util;

import com.mcc.webagent.model.dto.ContextBreakdownDTO;
import com.mcc.webagent.model.dto.DailyUsageAggDTO;
import com.mcc.webagent.model.dto.TurnTelemetryDTO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.vo.SessionTelemetryVO;
import com.mcc.webagent.model.vo.TurnUsageVO;
import com.mcc.webagent.model.vo.UserDailyUsageVO;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TurnTelemetryAssembler} 整会话聚合、{@code rewound} 隔离、单轮回显与每日序列补零单元测试。
 *
 * @author web-agent
 * @since 2026-12-23
 */
class TurnTelemetryAssemblerTest {

    @Test
    void aggregatesSessionExcludingActiveTurnAndSkippingRewoundContextWhilePreservingSpend() {
        ChatTurnPO turn1 = buildDoneTurn(10L, 1_000, 200, 700, 0, 50, 2, false, 40_000, 1_000_000,
                new ContextBreakdownDTO(8_000, 9_000, 23_000), 1_500L, 400L, 300L, 1, 1_200L, 200);
        // edit-last 回滚后的旧轮次：花费继续计入会话账本，但上下文锚点必须跳过
        ChatTurnPO rewoundTurn2 = buildDoneTurn(11L, 5_000, 500, 4_000, 100, 0, 3, true, 99_000, 1_000_000,
                new ContextBreakdownDTO(8_000, 9_000, 82_000), 2_000L, 600L, 500L, 1, 1_500L, 500);
        // 正在运行的活跃轮次：必须排除，避免刷新续连 SSE 时双算
        ChatTurnPO activeTurn3 = new ChatTurnPO();
        activeTurn3.setId(12L);
        activeTurn3.setStatus("RUNNING");
        activeTurn3.setPromptTokens(9_999);
        activeTurn3.setCompletionTokens(999);
        activeTurn3.setStepCount(9);

        SessionTelemetryVO vo = TurnTelemetryAssembler.aggregateSession(
                List.of(turn1, rewoundTurn2, activeTurn3), 12L);

        assertThat(vo).isNotNull();
        assertThat(vo.getTurns()).isEqualTo(2);
        assertThat(vo.getSteps()).isEqualTo(5);
        assertThat(vo.getTotalTokens()).isEqualTo(6_700L);
        assertThat(vo.getCacheReadTokens()).isEqualTo(4_700L);
        assertThat(vo.getCacheWriteTokens()).isEqualTo(100L);
        assertThat(vo.getUncachedInputTokens()).isEqualTo(1_200L);
        assertThat(vo.getOutputTokens()).isEqualTo(700L);
        assertThat(vo.getReasoningTokens()).isEqualTo(50L);
        assertThat(vo.getLlmMs()).isEqualTo(3_500L);
        assertThat(vo.getToolMs()).isEqualTo(1_000L);
        assertThat(vo.getTtftMs()).isEqualTo(800L);
        assertThat(vo.getTtftSteps()).isEqualTo(2);
        assertThat(vo.getDecodeMs()).isEqualTo(2_700L);
        assertThat(vo.getDecodeTokens()).isEqualTo(700L);
        // 上下文锚点回退至未回滚的 turn1（40,000），而非已回滚的 rewoundTurn2（99,000）
        assertThat(vo.getContext()).isNotNull();
        assertThat(vo.getContext().getUsedTokens()).isEqualTo(40_000);
        assertThat(vo.getContext().getContextWindow()).isEqualTo(1_000_000);
        assertThat(vo.getContext().getBreakdown().getMessageTokens()).isEqualTo(23_000);

        // 单轮消息用量投影
        TurnUsageVO msgUsage = TurnTelemetryAssembler.toMessageUsage(turn1);
        assertThat(msgUsage).isNotNull();
        assertThat(msgUsage.getPromptTokens()).isEqualTo(1_000);
        assertThat(msgUsage.getCachedTokens()).isEqualTo(700);
        assertThat(msgUsage.getReasoningTokens()).isEqualTo(50);
        assertThat(msgUsage.getStepCount()).isEqualTo(2);
        assertThat(msgUsage.getLlmMs()).isEqualTo(1_500L);
        assertThat(msgUsage.getToolMs()).isEqualTo(400L);
    }

    @Test
    void returnsNullForEmptySessionAndZeroFillsContinuousDailyUsagePoints() {
        assertThat(TurnTelemetryAssembler.aggregateSession(List.of(), null)).isNull();

        LocalDate today = LocalDate.of(2026, 12, 23);
        DailyUsageAggDTO d1 = new DailyUsageAggDTO();
        d1.setDay("2026-12-21");
        d1.setPromptTokens(2_000L);
        d1.setCompletionTokens(500L);
        d1.setCachedTokens(1_500L);
        d1.setCacheCreationTokens(100L);
        d1.setReasoningTokens(200L);
        d1.setTurnCount(2L);
        d1.setStepCount(5L);

        DailyUsageAggDTO dToday = new DailyUsageAggDTO();
        dToday.setDay("2026-12-23");
        dToday.setPromptTokens(10_000L);
        dToday.setCompletionTokens(1_000L);
        dToday.setCachedTokens(9_000L);
        dToday.setCacheCreationTokens(0L);
        dToday.setReasoningTokens(300L);
        dToday.setTurnCount(1L);
        dToday.setStepCount(3L);

        UserDailyUsageVO dailyVO = TurnTelemetryAssembler.assembleUserDaily(List.of(d1, dToday), 4, today);
        assertThat(dailyVO.getDays()).isEqualTo(4);
        assertThat(dailyVO.getDaily()).hasSize(4);
        assertThat(dailyVO.getDaily().get(0).getDate()).isEqualTo("2026-12-20");
        assertThat(dailyVO.getDaily().get(0).getTotalTokens()).isZero();
        assertThat(dailyVO.getDaily().get(1).getDate()).isEqualTo("2026-12-21");
        assertThat(dailyVO.getDaily().get(1).getUncachedInputTokens()).isEqualTo(400L);
        assertThat(dailyVO.getDaily().get(2).getDate()).isEqualTo("2026-12-22");
        assertThat(dailyVO.getDaily().get(2).getTotalTokens()).isZero();
        assertThat(dailyVO.getDaily().get(3).getDate()).isEqualTo("2026-12-23");
        assertThat(dailyVO.getDaily().get(3).getTotalTokens()).isEqualTo(11_000L);

        assertThat(dailyVO.getToday().getTotalTokens()).isEqualTo(11_000L);
        assertThat(dailyVO.getToday().getCacheReadTokens()).isEqualTo(9_000L);
        assertThat(dailyVO.getSummary().getTotalTokens()).isEqualTo(13_500L);
        assertThat(dailyVO.getSummary().getTurnCount()).isEqualTo(3L);
        assertThat(dailyVO.getSummary().getStepCount()).isEqualTo(8L);
    }

    private static ChatTurnPO buildDoneTurn(
            Long id,
            int prompt,
            int completion,
            int cached,
            int cacheWrite,
            int reasoning,
            int steps,
            boolean rewound,
            int ctxTokens,
            int ctxWindow,
            ContextBreakdownDTO breakdown,
            long llmMs,
            long toolMs,
            long ttftMs,
            int ttftSteps,
            long decodeMs,
            int decodeTokens) {
        TurnTelemetryDTO dto = new TurnTelemetryDTO();
        dto.setLlmMs(llmMs);
        dto.setToolMs(toolMs);
        dto.setTtftMs(ttftMs);
        dto.setTtftSteps(ttftSteps);
        dto.setDecodeMs(decodeMs);
        dto.setDecodeTokens(decodeTokens);
        dto.setContextTokens(ctxTokens);
        dto.setContextWindow(ctxWindow);
        dto.setContextBreakdown(breakdown);

        ChatTurnPO turn = new ChatTurnPO();
        turn.setId(id);
        turn.setStatus("DONE");
        turn.setPromptTokens(prompt);
        turn.setCompletionTokens(completion);
        turn.setCachedTokens(cached);
        turn.setCacheCreationTokens(cacheWrite);
        turn.setReasoningTokens(reasoning);
        turn.setStepCount(steps);
        turn.setRewound(rewound);
        turn.setElapsedMs(llmMs + toolMs);
        turn.setTelemetry(dto);
        return turn;
    }
}
