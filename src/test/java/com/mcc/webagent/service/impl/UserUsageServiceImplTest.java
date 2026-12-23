package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.model.dto.DailyUsageAggDTO;
import com.mcc.webagent.model.vo.UserDailyUsageVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import static com.mcc.webagent.common.util.TurnTelemetryAssembler.DEFAULT_USAGE_ZONE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link UserUsageServiceImpl} 周期限幅（1..90）与 PostgreSQL 按日聚合委托单元测试。
 *
 * @author web-agent
 * @since 2026-12-23
 */
class UserUsageServiceImplTest {

    @AfterEach
    void tearDown() {
        UserContextUtils.clear();
    }

    @Test
    void clampsDaysRangeAndDelegatesDailyAggregationToMapper() {
        assertThat(UserUsageServiceImpl.clampDays(null)).isEqualTo(14);
        assertThat(UserUsageServiceImpl.clampDays(0)).isEqualTo(1);
        assertThat(UserUsageServiceImpl.clampDays(-5)).isEqualTo(1);
        assertThat(UserUsageServiceImpl.clampDays(30)).isEqualTo(30);
        assertThat(UserUsageServiceImpl.clampDays(365)).isEqualTo(90);

        ChatTurnMapper mapper = Mockito.mock(ChatTurnMapper.class);
        UserUsageServiceImpl service = new UserUsageServiceImpl(mapper);

        String todayStr = LocalDate.now(DEFAULT_USAGE_ZONE).toString();
        DailyUsageAggDTO row = new DailyUsageAggDTO();
        row.setDay(todayStr);
        row.setPromptTokens(50_000L);
        row.setCompletionTokens(5_000L);
        row.setCachedTokens(45_000L);
        row.setCacheCreationTokens(0L);
        row.setReasoningTokens(1_000L);
        row.setTurnCount(3L);
        row.setStepCount(9L);
        when(mapper.selectDailyUsageByUser(eq(42L), any(OffsetDateTime.class))).thenReturn(List.of(row));

        UserContextUtils.setUserId(42L);
        UserDailyUsageVO vo = service.getDailyUsage(7);

        verify(mapper).selectDailyUsageByUser(eq(42L), any(OffsetDateTime.class));
        assertThat(vo.getDays()).isEqualTo(7);
        assertThat(vo.getDaily()).hasSize(7);
        assertThat(vo.getToday().getTotalTokens()).isEqualTo(55_000L);
        assertThat(vo.getToday().getCacheReadTokens()).isEqualTo(45_000L);
        assertThat(vo.getToday().getUncachedInputTokens()).isEqualTo(5_000L);
        assertThat(vo.getSummary().getTurnCount()).isEqualTo(3L);
    }
}
