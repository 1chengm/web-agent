package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.util.TurnTelemetryAssembler;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.model.dto.DailyUsageAggDTO;
import com.mcc.webagent.model.vo.UserDailyUsageVO;
import com.mcc.webagent.service.UserUsageService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * {@link UserUsageService} 默认实现：通过 {@link ChatTurnMapper} 在 PostgreSQL 端直接按日 {@code GROUP BY} 聚合，
 * 最多拉取 90 行结果并在应用侧补齐空日序列，不扫描 {@code telemetry jsonb}。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Service
@RequiredArgsConstructor
public class UserUsageServiceImpl implements UserUsageService {

    public static final int DEFAULT_DAYS = 14;
    public static final int MIN_DAYS = 1;
    public static final int MAX_DAYS = 90;

    private final ChatTurnMapper chatTurnMapper;

    @Override
    public UserDailyUsageVO getDailyUsage(Integer days) {
        Long userId = UserContextUtils.requireUserId();
        int safeDays = clampDays(days);
        LocalDate today = LocalDate.now(TurnTelemetryAssembler.DEFAULT_USAGE_ZONE);
        OffsetDateTime since = today.minusDays(safeDays - 1L)
                .atStartOfDay(TurnTelemetryAssembler.DEFAULT_USAGE_ZONE)
                .toOffsetDateTime();
        List<DailyUsageAggDTO> rows = chatTurnMapper.selectDailyUsageByUser(userId, since);
        return TurnTelemetryAssembler.assembleUserDaily(rows, safeDays, today);
    }

    static int clampDays(Integer days) {
        if (days == null) {
            return DEFAULT_DAYS;
        }
        return Math.max(MIN_DAYS, Math.min(MAX_DAYS, days));
    }
}
