package com.mcc.webagent.agent.context;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.model.ModelFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * PPT 流水线运行态控制上下文（不可序列化，专注 SSE 事件映射与协作式中断信号，与纯业务 {@code *Param} 严格分离）。
 *
 * @param eventMapper   SSE 事件映射器（画布直改或静默执行时可为 {@code null}）
 * @param stopRequested 协作式取消标志位（无中断控制时可为 {@code null}）
 * @author web-agent
 * @since 2026-12-06
 */
public record PptRunContext(
        AgentEventMapper eventMapper,
        AtomicBoolean stopRequested,
        ModelFactory.ResolvedModel resolvedModel) {

    private static final PptRunContext NONE = new PptRunContext(null, null, null);

    public PptRunContext(AgentEventMapper eventMapper, AtomicBoolean stopRequested) {
        this(eventMapper, stopRequested, null);
    }

    /**
     * 空运行上下文（空对象模式，用于画布直改或无需事件推流与中断的场景）。
     */
    public static PptRunContext none() {
        return NONE;
    }

    /**
     * 按需构造运行态上下文，双参数均为空时复用单例 {@link #NONE}。
     */
    public static PptRunContext of(AgentEventMapper eventMapper, AtomicBoolean stopRequested) {
        return of(eventMapper, stopRequested, null);
    }

    public static PptRunContext of(
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested,
            ModelFactory.ResolvedModel resolvedModel) {
        if (eventMapper == null && stopRequested == null && resolvedModel == null) {
            return NONE;
        }
        return new PptRunContext(eventMapper, stopRequested, resolvedModel);
    }

    /**
     * 从单轮 Agent PPT 上下文提取运行态控制句柄。
     */
    public static PptRunContext from(TurnPptContext turnContext) {
        if (turnContext == null) {
            return NONE;
        }
        return of(turnContext.eventMapper(), turnContext.stopRequested(), turnContext.resolvedModel());
    }

    /**
     * 安全空值兜底，确保下游持有的运行态上下文永不为 {@code null}。
     */
    public static PptRunContext orNone(PptRunContext context) {
        return context != null ? context : NONE;
    }

    public boolean isStopRequested() {
        return stopRequested != null && stopRequested.get();
    }
}
