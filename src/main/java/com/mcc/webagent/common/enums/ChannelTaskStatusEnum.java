package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * IM 渠道轻量任务账本（{@code channel_task}）生命周期状态枚举。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public enum ChannelTaskStatusEnum {

    /**
     * 任务分支正在后台执行中。
     */
    RUNNING("RUNNING", "处理中"),

    /**
     * PPT 大纲草稿已生成，等待用户确认或修改。
     */
    OUTLINE_DRAFT("OUTLINE_DRAFT", "大纲待确认"),

    /**
     * Web 应用预览版已构建完成，尚未正式发布。
     */
    PREVIEW("PREVIEW", "预览版已就绪"),

    /**
     * 任务最终产物已就绪（如 PPT 已导出可下载）。
     */
    READY("READY", "已完成"),

    /**
     * Web 应用已正式发布并生成公开访问链接。
     */
    PUBLISHED("PUBLISHED", "已发布"),

    /**
     * 任务已手动停止。
     */
    STOPPED("STOPPED", "已停止"),

    /**
     * 任务执行失败。
     */
    FAILED("FAILED", "执行失败");

    private final String code;
    private final String displayLabel;

    ChannelTaskStatusEnum(String code, String displayLabel) {
        this.code = code;
        this.displayLabel = displayLabel;
    }

    public String getCode() {
        return code;
    }

    public String getDisplayLabel() {
        return displayLabel;
    }

    public boolean matches(String raw) {
        return raw != null && code.equalsIgnoreCase(raw.trim());
    }

    /**
     * 按状态编码（大小写不敏感）解析任务状态枚举。
     */
    public static Optional<ChannelTaskStatusEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (ChannelTaskStatusEnum item : values()) {
            if (item.code.equals(normalized)) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }
}
