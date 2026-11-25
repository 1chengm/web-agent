package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.AgentModeEnum;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 单轮 Agent 执行上下文。
 *
 * @param userId            所属用户 ID
 * @param conversationId    会话 ID
 * @param turnId            轮次 ID
 * @param sessionId         AgentScope 会话隔离键
 * @param mode              交互模式枚举
 * @param siteId            绑定站点 ID（{@code chat} 模式为 null）
 * @param userContent       本轮用户输入内容
 * @param seedContext       跨模式派生摘要
 * @param injectSeedContext 是否在本轮首轮注入 {@code <context_summary>}
 * @param eventMapper       SSE 事件映射器
 * @param stopRequested     停止中断标志位
 * @author mcc
 * @since 2026-11-24
 */
public record TurnExecutionContext(
        Long userId,
        Long conversationId,
        Long turnId,
        String sessionId,
        AgentModeEnum mode,
        Long siteId,
        String userContent,
        String seedContext,
        boolean injectSeedContext,
        AgentEventMapper eventMapper,
        AtomicBoolean stopRequested) {

    /**
     * 构造发送给 AgentScope 的用户输入（派生会话首轮自动前置注入 {@code <context_summary>}）。
     *
     * @return 最终提示词文本
     */
    public String buildPromptWithOptionalSeed() {
        if (injectSeedContext && seedContext != null && !seedContext.isBlank()) {
            return "<context_summary>\n" + seedContext.trim() + "\n</context_summary>\n\n" + userContent;
        }
        return userContent;
    }
}
