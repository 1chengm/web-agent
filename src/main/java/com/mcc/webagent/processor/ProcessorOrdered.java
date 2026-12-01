package com.mcc.webagent.processor;

/**
 * 可排序处理器契约。
 * <p>约定：{@link #order()} 返回值<strong>越大越先执行</strong>（{@link ProcessorUtil} 按降序排序）。</p>
 *
 * @author web-agent
 * @since 2026-12-02
 */
public interface ProcessorOrdered {

    /**
     * 默认排序值。
     */
    int DEFAULT_ORDER = 0;

    /**
     * 排序权重（越大越先执行）。
     */
    int order();
}
