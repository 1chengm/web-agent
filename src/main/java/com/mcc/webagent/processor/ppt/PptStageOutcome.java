package com.mcc.webagent.processor.ppt;

/**
 * PPT 单步处理器执行结果信号（极简流转控制，不含魔法阶段名与无用统计字段）。
 *
 * @param signal 管线流转控制信号（继续执行后续按 {@code order} 排好序的处理器 / 立即短路终止）
 * @param reason 短路原因说明（仅 {@link FlowSignal#SHORT_CIRCUIT} 时非空）
 * @author web-agent
 * @since 2026-12-02
 */
public record PptStageOutcome(FlowSignal signal, String reason) {

    public enum FlowSignal {
        CONTINUE,
        SHORT_CIRCUIT
    }

    private static final PptStageOutcome CONTINUED = new PptStageOutcome(FlowSignal.CONTINUE, null);

    /**
     * 本阶段正常完成，交由编排器按 {@code order} 继续执行后续处理器。
     */
    public static PptStageOutcome continued() {
        return CONTINUED;
    }

    /**
     * 本阶段完成并请求编排器立即短路（如暂停断点、大纲态无需渲染）。
     */
    public static PptStageOutcome shortCircuit(String reason) {
        return new PptStageOutcome(FlowSignal.SHORT_CIRCUIT, reason);
    }

    public boolean isShortCircuit() {
        return signal == FlowSignal.SHORT_CIRCUIT;
    }
}
