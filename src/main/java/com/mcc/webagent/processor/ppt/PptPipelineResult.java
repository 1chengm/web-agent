package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.model.po.PptDeckPO;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * PPT 处理器管线极简执行轨迹：记录最终 {@link PptDeckPO}、实际执行过的处理器类名及短路原因。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Getter
public class PptPipelineResult {

    @Setter
    private PptDeckPO deck;

    private final List<String> executedStages = new ArrayList<>();

    private boolean shortCircuited;

    private String shortCircuitReason;

    public static PptPipelineResult empty() {
        return new PptPipelineResult();
    }

    public void record(String stageName, PptStageOutcome outcome) {
        if (stageName != null && !stageName.isBlank()) {
            executedStages.add(stageName);
        }
        if (outcome != null && outcome.isShortCircuit()) {
            this.shortCircuited = true;
            this.shortCircuitReason = outcome.reason();
        }
    }

    public List<String> getExecutedStages() {
        return Collections.unmodifiableList(executedStages);
    }
}
