package com.mcc.webagent.service;

import com.mcc.webagent.model.request.DeleteDailyMemoryRequest;
import com.mcc.webagent.model.request.UpdateUserMemoryRequest;
import com.mcc.webagent.model.vo.UserMemoryVO;

/**
 * 用户级长期记忆手动维护业务服务接口（基于 {@code SharedUserMemoryStore} 实现 User 级隔离与跨模式共享）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
public interface UserMemoryService {

    /**
     * 查询指定用户的核心长期记忆（{@code MEMORY.md}）与按日归档记忆列表。
     *
     * @param userId 当前登录用户 ID
     * @return 用户长期记忆视图
     */
    UserMemoryVO getUserMemory(Long userId);

    /**
     * 手动覆盖保存或清空指定用户的核心长期记忆（{@code MEMORY.md}）。
     *
     * @param userId  当前登录用户 ID
     * @param request 更新请求
     * @return 更新后的最新用户长期记忆视图
     */
    UserMemoryVO updateUserMemory(Long userId, UpdateUserMemoryRequest request);

    /**
     * 删除指定用户的单条按日归档记忆文件（{@code memory/YYYY-MM-DD.md}）。
     *
     * @param userId  当前登录用户 ID
     * @param request 删除请求
     * @return 删除后的最新用户长期记忆视图
     */
    UserMemoryVO deleteDailyMemory(Long userId, DeleteDailyMemoryRequest request);
}
