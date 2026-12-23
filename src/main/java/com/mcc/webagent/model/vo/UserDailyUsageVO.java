package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 用户每日用量聚合响应视图对象（{@code GET /api/users/usage/daily}）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserDailyUsageVO {

    private int days;

    private UsageBucketVO today;

    private UsageBucketVO summary;

    private List<DailyUsagePointVO> daily;
}
