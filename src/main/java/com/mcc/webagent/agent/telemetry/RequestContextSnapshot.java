package com.mcc.webagent.agent.telemetry;

import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.Model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单次模型调用请求边界的轻量不可变元数据快照：
 * 由无状态 {@code RequestContextMiddleware} 构造并原地附加到 {@code ModelCallStartEvent.metadata}，
 * 序列化格式仅含 JSON 原始类型，天然兼容 Jackson 2/3。
 *
 * @param modelName     实际调用的模型名（可为空）
 * @param contextWindow 模型上报的上下文窗口上限（{@code <= 0} 表示模型未声明）
 * @param breakdown     请求体 3 项上下文构成估算
 * @author web-agent
 * @since 2026-12-23
 */
public record RequestContextSnapshot(
        String modelName,
        int contextWindow,
        ContextBreakdown breakdown) {

    public static final String METADATA_KEY = "request_context";

    public static RequestContextSnapshot from(ModelCallInput input) {
        if (input == null) {
            return new RequestContextSnapshot(null, 0, ContextBreakdown.ZERO);
        }
        Model model = input.model();
        String modelName = model != null ? model.getModelName() : null;
        int contextWindow = model != null ? Math.max(0, model.getContextWindowSize()) : 0;
        ContextBreakdown breakdown = ContextBreakdownEstimator.estimate(input.messages(), input.tools());
        return new RequestContextSnapshot(modelName, contextWindow, breakdown);
    }

    public Map<String, Object> toMetadataMap() {
        Map<String, Object> map = new LinkedHashMap<>(4);
        if (modelName != null && !modelName.isBlank()) {
            map.put("modelName", modelName.trim());
        }
        if (contextWindow > 0) {
            map.put("contextWindow", contextWindow);
        }
        if (breakdown != null) {
            map.put("breakdown", breakdown.toMap());
        }
        return map;
    }

    public static RequestContextSnapshot fromMetadataMap(Object raw) {
        if (raw instanceof RequestContextSnapshot snapshot) {
            return snapshot;
        }
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        String modelName = map.get("modelName") != null ? String.valueOf(map.get("modelName")).trim() : null;
        if (modelName != null && modelName.isEmpty()) {
            modelName = null;
        }
        int contextWindow = 0;
        Object rawWin = map.get("contextWindow");
        if (rawWin instanceof Number n) {
            contextWindow = Math.max(0, n.intValue());
        } else if (rawWin instanceof String s && !s.isBlank()) {
            try {
                contextWindow = Math.max(0, Integer.parseInt(s.trim()));
            } catch (NumberFormatException ignored) {
                contextWindow = 0;
            }
        }
        ContextBreakdown breakdown = ContextBreakdown.fromMap(map.get("breakdown"));
        return new RequestContextSnapshot(modelName, contextWindow, breakdown);
    }
}
