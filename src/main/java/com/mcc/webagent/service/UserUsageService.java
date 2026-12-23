package com.mcc.webagent.service;

import com.mcc.webagent.model.vo.UserDailyUsageVO;

/**
 * 用户维度 Token 用量统计服务接口。
 *
 * @author web-agent
 * @since 2026-12-23
 */
public interface UserUsageService {

    /**
     * 查询当前登录用户近 {@code days} 天的每日用量聚合（默认 14 天，限幅 1..90 天）。
     *
     * @param days 统计天数窗口（可空，默认 14）
     * @return 按日升序、空日零填充的用量聚合视图
     */
    UserDailyUsageVO getDailyUsage(Integer days);
}
