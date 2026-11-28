package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * PPT 演示文稿整体生命周期状态枚举（与 {@link PptStageEnum} 阶段正交）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
public enum PptDeckStatusEnum {

    /**
     * 已生成结构化大纲草稿，等待人工确认或微调。
     */
    OUTLINE_DRAFT("OUTLINE_DRAFT"),

    /**
     * 正在后台执行某阶段流水线任务。
     */
    RUNNING("RUNNING"),

    /**
     * 中途主动停止或进程重启后保留已完成页，等待断点续做。
     */
    PAUSED("PAUSED"),

    /**
     * 全量渲染并上传归档完成，可随时预览与下载。
     */
    READY("READY"),

    /**
     * 发生不可恢复的整阶段异常。
     */
    FAILED("FAILED");

    private final String code;

    PptDeckStatusEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean matches(String value) {
        return value != null && code.equalsIgnoreCase(value.trim());
    }

    public static Optional<PptDeckStatusEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (PptDeckStatusEnum status : values()) {
            if (status.code.equals(normalized)) {
                return Optional.of(status);
            }
        }
        return Optional.empty();
    }
}
