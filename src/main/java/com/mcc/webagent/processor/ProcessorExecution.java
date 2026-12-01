package com.mcc.webagent.processor;

/**
 * 单次处理器执行结果包装（替代三方 {@code Pair<Boolean, R>}）。
 *
 * @param executed 是否命中 {@link PipelineProcessor#accept(Object)} 并实际执行
 * @param result   实际执行时的返回值；未执行时为 {@code null}
 * @param <R>      结果类型
 * @author web-agent
 * @since 2026-12-02
 */
public record ProcessorExecution<R>(boolean executed, R result) {

    public static <R> ProcessorExecution<R> executed(R result) {
        return new ProcessorExecution<>(true, result);
    }

    public static <R> ProcessorExecution<R> skipped() {
        return new ProcessorExecution<>(false, null);
    }
}
