package com.mcc.webagent.processor;

/**
 * 处理器支持的类型（场景/分类键），供 {@link ProcessorUtil#processorList(String, java.util.List)} 做预过滤使用。
 *
 * @author web-agent
 * @since 2026-12-02
 */
public interface ProcessorTypeAware {

    /**
     * 声明该处理器参与的场景/类型键数组。
     */
    String[] type();
}
