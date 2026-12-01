package com.mcc.webagent.processor;

import com.mcc.webagent.common.exception.BusinessException;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 通用处理器执行、预过滤与降序排序工具类（纯 JDK 21，无额外二方依赖）。
 *
 * @author web-agent
 * @since 2026-12-02
 */
public final class ProcessorUtil {

    private ProcessorUtil() {
    }

    /**
     * 模板方法骨架：先 {@link PipelineProcessor#accept(Object)} 再 {@link PipelineProcessor#process(Object)}，
     * 返回 {@link ProcessorExecution} 标识是否执行及阶段产出。
     */
    public static <T, R> ProcessorExecution<R> execute(T context, PipelineProcessor<T, R> processor) {
        if (context == null) {
            throw BusinessException.badRequest("processor context must not be null");
        }
        if (processor == null) {
            throw BusinessException.badRequest("processor must not be null");
        }
        if (processor.accept(context)) {
            return ProcessorExecution.executed(processor.process(context));
        }
        return ProcessorExecution.skipped();
    }

    /**
     * 判断 {@code typeAware} 是否支持给定场景键（防御 {@code type() == null} 及空数组/null 元素）。
     */
    public static boolean typeMatches(String type, ProcessorTypeAware typeAware) {
        if (type == null || type.isBlank() || typeAware == null) {
            return false;
        }
        String[] supportedTypes = typeAware.type();
        if (supportedTypes == null || supportedTypes.length == 0) {
            return false;
        }
        for (String expected : supportedTypes) {
            if (expected != null && type.equals(expected)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 预过滤 + 排序：对实现 {@link ProcessorTypeAware} 的处理器按 {@code type} 过滤（未实现者无条件保留），
     * 再按 {@link ProcessorOrdered#order()} 降序排序（数值越大越先执行）。
     */
    public static <P extends PipelineProcessor<?, ?>> List<P> processorList(String type, List<P> processorList) {
        if (processorList == null || processorList.isEmpty()) {
            return List.of();
        }
        List<P> filtered = new ArrayList<>(processorList.size());
        for (P processor : processorList) {
            if (processor == null) {
                continue;
            }
            if (processor instanceof ProcessorTypeAware typeAware) {
                if (typeMatches(type, typeAware)) {
                    filtered.add(processor);
                }
            } else {
                filtered.add(processor);
            }
        }
        return processorList(filtered);
    }

    /**
     * 按 {@link ProcessorOrdered#order()} 降序排序（数值越大越先执行），返回不可变副本。
     */
    public static <P extends ProcessorOrdered> List<P> processorList(List<P> processorList) {
        if (processorList == null || processorList.isEmpty()) {
            return List.of();
        }
        List<P> sorted = new ArrayList<>(processorList.size());
        for (P processor : processorList) {
            if (Objects.nonNull(processor)) {
                sorted.add(processor);
            }
        }
        sorted.sort((p1, p2) -> Integer.compare(p2.order(), p1.order()));
        return List.copyOf(sorted);
    }
}
