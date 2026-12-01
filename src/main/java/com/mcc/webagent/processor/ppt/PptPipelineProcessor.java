package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.processor.PipelineProcessor;
import com.mcc.webagent.processor.ProcessorTypeAware;

/**
 * PPT 业务管线处理器统一契约：{@link PipelineProcessor}（执行语义 + 降序排序）+ {@link ProcessorTypeAware}（场景归类）。
 *
 * @author web-agent
 * @since 2026-12-02
 */
public interface PptPipelineProcessor
        extends PipelineProcessor<PptPipelineContext, PptStageOutcome>, ProcessorTypeAware {
}
