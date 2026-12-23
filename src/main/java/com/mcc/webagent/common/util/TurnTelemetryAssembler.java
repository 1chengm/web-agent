package com.mcc.webagent.common.util;

import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.model.dto.ContextBreakdownDTO;
import com.mcc.webagent.model.dto.DailyUsageAggDTO;
import com.mcc.webagent.model.dto.TurnTelemetryDTO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.vo.ContextBreakdownVO;
import com.mcc.webagent.model.vo.ContextUsageVO;
import com.mcc.webagent.model.vo.DailyUsagePointVO;
import com.mcc.webagent.model.vo.SessionTelemetryVO;
import com.mcc.webagent.model.vo.TurnUsageVO;
import com.mcc.webagent.model.vo.UsageBucketVO;
import com.mcc.webagent.model.vo.UserDailyUsageVO;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 轮次遥测无状态读模型投影器（纯静态工具，零 Spring 耦合）：
 * 基于单一真源账本 {@code chat_turn} 投影整会话遥测、助手单轮用量与用户每日用量聚合。
 *
 * @author web-agent
 * @since 2026-12-23
 */
public final class TurnTelemetryAssembler {

    public static final ZoneId DEFAULT_USAGE_ZONE = ZoneId.of("Asia/Shanghai");

    private TurnTelemetryAssembler() {
    }

    /**
     * 将单条 {@link ChatTurnPO} 投影为助手消息附带的单轮用量 {@link TurnUsageVO}（无消耗记录返回 {@code null}）。
     */
    public static TurnUsageVO toMessageUsage(ChatTurnPO turn) {
        if (turn == null) {
            return null;
        }
        int prompt = nonNeg(turn.getPromptTokens());
        int completion = nonNeg(turn.getCompletionTokens());
        int steps = nonNeg(turn.getStepCount());
        if (prompt == 0 && completion == 0 && steps == 0) {
            return null;
        }
        int cached = Math.min(nonNeg(turn.getCachedTokens()), prompt);
        int cacheWrite = Math.min(nonNeg(turn.getCacheCreationTokens()), Math.max(0, prompt - cached));
        int reasoning = Math.min(nonNeg(turn.getReasoningTokens()), completion);
        long elapsedMs = turn.getElapsedMs() != null ? Math.max(0L, turn.getElapsedMs()) : 0L;
        TurnTelemetryDTO tel = turn.getTelemetry();
        long llmMs = tel != null ? Math.max(0L, tel.getLlmMs()) : 0L;
        long toolMs = tel != null ? Math.max(0L, tel.getToolMs()) : 0L;
        return new TurnUsageVO(
                prompt,
                completion,
                cached,
                cacheWrite,
                reasoning,
                elapsedMs,
                steps > 0 ? steps : 1,
                llmMs,
                toolMs);
    }

    /**
     * 将会话下全部 {@code chat_turn} 聚合为整会话遥测快照 {@link SessionTelemetryVO}：
     * <ul>
     *   <li>自动排除正在执行的活跃轮次（{@code excludeActiveTurnId} 或 {@code RUNNING}/{@code WAITING_INPUT}）防刷新重连双算；</li>
     *   <li>保留 {@code rewound = true} 轮次的已消耗 Token 与统计（不丢账），但上下文水位仅取最新一条 {@code rewound = false} 的终态轮次。</li>
     * </ul>
     */
    public static SessionTelemetryVO aggregateSession(List<ChatTurnPO> turns, Long excludeActiveTurnId) {
        if (turns == null || turns.isEmpty()) {
            return null;
        }
        int turnCount = 0;
        int totalSteps = 0;
        long llmMs = 0L;
        long toolMs = 0L;
        long ttftMs = 0L;
        int ttftSteps = 0;
        long decodeMs = 0L;
        long decodeTokens = 0L;

        long uncachedInput = 0L;
        long cacheRead = 0L;
        long cacheWrite = 0L;
        long output = 0L;
        long reasoning = 0L;
        long totalTokens = 0L;

        long latestContextTurnId = Long.MIN_VALUE;
        ContextUsageVO latestContext = null;

        for (ChatTurnPO turn : turns) {
            if (turn == null) {
                continue;
            }
            if (excludeActiveTurnId != null && Objects.equals(excludeActiveTurnId, turn.getId())) {
                continue;
            }
            if (turn.getStatus() != null && !TurnStatusEnum.isTerminalStatus(turn.getStatus())) {
                continue;
            }
            int in = nonNeg(turn.getPromptTokens());
            int out = nonNeg(turn.getCompletionTokens());
            int steps = nonNeg(turn.getStepCount());
            int cRead = Math.min(nonNeg(turn.getCachedTokens()), in);
            int cWrite = Math.min(nonNeg(turn.getCacheCreationTokens()), Math.max(0, in - cRead));
            int uncached = Math.max(0, in - cRead - cWrite);
            int reas = Math.min(nonNeg(turn.getReasoningTokens()), out);

            boolean hasActivity = steps > 0 || in > 0 || out > 0;
            if (hasActivity) {
                turnCount++;
                totalSteps += (steps > 0 ? steps : 1);
            }
            uncachedInput += uncached;
            cacheRead += cRead;
            cacheWrite += cWrite;
            output += out;
            reasoning += reas;
            totalTokens += (long) in + out;

            TurnTelemetryDTO tel = turn.getTelemetry();
            if (tel != null) {
                llmMs += Math.max(0L, tel.getLlmMs());
                toolMs += Math.max(0L, tel.getToolMs());
                ttftMs += Math.max(0L, tel.getTtftMs());
                ttftSteps += Math.max(0, tel.getTtftSteps());
                decodeMs += Math.max(0L, tel.getDecodeMs());
                decodeTokens += Math.max(0, tel.getDecodeTokens());

                boolean isRewound = Boolean.TRUE.equals(turn.getRewound());
                if (!isRewound && tel.getContextTokens() != null && tel.getContextTokens() > 0) {
                    long candidateId = turn.getId() != null ? turn.getId() : 0L;
                    if (latestContext == null || candidateId >= latestContextTurnId) {
                        latestContextTurnId = candidateId;
                        int win = (tel.getContextWindow() != null && tel.getContextWindow() > 0)
                                ? tel.getContextWindow()
                                : ModelFactory.DEFAULT_CONTEXT_WINDOW;
                        latestContext = new ContextUsageVO(
                                tel.getContextTokens(),
                                win,
                                toBreakdownVO(tel.getContextBreakdown()));
                    }
                }
            }
        }

        if (turnCount == 0 && totalTokens == 0L && latestContext == null) {
            return null;
        }
        return new SessionTelemetryVO(
                turnCount,
                totalSteps,
                llmMs,
                toolMs,
                ttftMs,
                ttftSteps,
                decodeMs,
                decodeTokens,
                totalTokens,
                uncachedInput,
                cacheRead,
                cacheWrite,
                output,
                reasoning,
                latestContext);
    }

    /**
     * 将 PostgreSQL 按日 {@code GROUP BY} 返回行零填充为连续 {@code days} 天序列并汇总 {@code today} 与 {@code summary}。
     */
    public static UserDailyUsageVO assembleUserDaily(
            List<DailyUsageAggDTO> aggregatedRows, int days, LocalDate today) {
        int safeDays = Math.max(1, days);
        LocalDate anchorToday = today != null ? today : LocalDate.now(DEFAULT_USAGE_ZONE);
        Map<String, DailyUsageAggDTO> byDay = new HashMap<>(safeDays * 2);
        if (aggregatedRows != null) {
            for (DailyUsageAggDTO row : aggregatedRows) {
                if (row != null && row.getDay() != null && !row.getDay().isBlank()) {
                    byDay.put(row.getDay().trim(), row);
                }
            }
        }

        List<DailyUsagePointVO> points = new ArrayList<>(safeDays);
        long sumTotal = 0L;
        long sumUncached = 0L;
        long sumCacheRead = 0L;
        long sumCacheWrite = 0L;
        long sumOutput = 0L;
        long sumReasoning = 0L;
        long sumTurns = 0L;
        long sumSteps = 0L;

        UsageBucketVO todayBucket = new UsageBucketVO(0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);

        for (int offset = safeDays - 1; offset >= 0; offset--) {
            String dayKey = anchorToday.minusDays(offset).toString();
            DailyUsageAggDTO row = byDay.get(dayKey);

            long in = row != null ? Math.max(0L, row.getPromptTokens()) : 0L;
            long out = row != null ? Math.max(0L, row.getCompletionTokens()) : 0L;
            long cRead = row != null ? Math.min(Math.max(0L, row.getCachedTokens()), in) : 0L;
            long cWrite = row != null
                    ? Math.min(Math.max(0L, row.getCacheCreationTokens()), Math.max(0L, in - cRead))
                    : 0L;
            long uncached = Math.max(0L, in - cRead - cWrite);
            long reas = row != null ? Math.min(Math.max(0L, row.getReasoningTokens()), out) : 0L;
            long total = in + out;
            long turns = row != null ? Math.max(0L, row.getTurnCount()) : 0L;
            long steps = row != null ? Math.max(0L, row.getStepCount()) : 0L;

            points.add(new DailyUsagePointVO(dayKey, total, uncached, cRead, cWrite, out, reas, turns, steps));

            sumTotal += total;
            sumUncached += uncached;
            sumCacheRead += cRead;
            sumCacheWrite += cWrite;
            sumOutput += out;
            sumReasoning += reas;
            sumTurns += turns;
            sumSteps += steps;

            if (offset == 0) {
                todayBucket = new UsageBucketVO(total, uncached, cRead, cWrite, out, reas, turns, steps);
            }
        }

        UsageBucketVO summaryBucket = new UsageBucketVO(
                sumTotal, sumUncached, sumCacheRead, sumCacheWrite, sumOutput, sumReasoning, sumTurns, sumSteps);
        return new UserDailyUsageVO(safeDays, todayBucket, summaryBucket, Collections.unmodifiableList(points));
    }

    private static ContextBreakdownVO toBreakdownVO(ContextBreakdownDTO dto) {
        if (dto == null) {
            return null;
        }
        return new ContextBreakdownVO(
                Math.max(0, dto.getSystemTokens()),
                Math.max(0, dto.getToolsTokens()),
                Math.max(0, dto.getMessageTokens()));
    }

    private static int nonNeg(Integer value) {
        return value != null && value > 0 ? value : 0;
    }
}
