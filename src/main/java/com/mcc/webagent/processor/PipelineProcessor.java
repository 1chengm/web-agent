package com.mcc.webagent.processor;

/**
 * 通用处理管线处理器：策略接口 + 模板方法骨架钩子（{@link #accept} / {@link #process}）。
 *
 * @param <T> 上下文类型（共享可变）
 * @param <R> 单步处理结果类型
 * @author web-agent
 * @since 2026-12-02
 */
public interface PipelineProcessor<T, R> extends ProcessorOrdered {

    /**
     * 运行时二次判定：当前上下文是否适用本阶段处理。
     */
    boolean accept(T context);

    /**
     * 执行本阶段处理逻辑并返回阶段结果。
     */
    R process(T context);

    /**
     * 默认排序值（降序：越大越先执行）。
     */
    @Override
    default int order() {
        return DEFAULT_ORDER;
    }
}
