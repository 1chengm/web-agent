package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * PPT 生成流水线正交阶段枚举（{@code OUTLINE -> SLIDES -> IMAGES -> RENDER}）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
public enum PptStageEnum {

    /**
     * 阶段 1：文档摄取与结构化大纲规划。
     */
    OUTLINE("OUTLINE"),

    /**
     * 阶段 2：按页虚拟线程并发内容填充与几何质检。
     */
    SLIDES("SLIDES"),

    /**
     * 阶段 3：配图解析阶段（V1 矢量占位直通；V2 扩展 AI 生图与补偿重试）。
     */
    IMAGES("IMAGES"),

    /**
     * 阶段 4：Apache POI 原生 PPTX 渲染、回读验证与 MinIO 归档。
     */
    RENDER("RENDER");

    private final String code;

    PptStageEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean matches(String value) {
        return value != null && code.equalsIgnoreCase(value.trim());
    }

    public static Optional<PptStageEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (PptStageEnum stage : values()) {
            if (stage.code.equals(normalized)) {
                return Optional.of(stage);
            }
        }
        return Optional.empty();
    }
}
