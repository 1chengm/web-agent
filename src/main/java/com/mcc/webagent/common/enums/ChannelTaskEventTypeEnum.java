package com.mcc.webagent.common.enums;

import lombok.Getter;

import java.util.Optional;

/**
 * IM 分支任务控制面活动事件类型枚举（对应 {@code channel_task_event.event_type}）。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Getter
public enum ChannelTaskEventTypeEnum {

    STARTED("STARTED", "发起任务"),
    CONTINUED("CONTINUED", "收到指令"),
    OUTLINE_READY("OUTLINE_READY", "大纲就绪"),
    PREVIEW_READY("PREVIEW_READY", "预览就绪"),
    FILES_READY("FILES_READY", "文件就绪"),
    PPT_READY("PPT_READY", "PPT就绪"),
    PUBLISHED("PUBLISHED", "已发布"),
    STOPPED("STOPPED", "已停止"),
    FAILED("FAILED", "执行失败");

    private final String code;
    private final String displayLabel;

    ChannelTaskEventTypeEnum(String code, String displayLabel) {
        this.code = code;
        this.displayLabel = displayLabel;
    }

    public static Optional<ChannelTaskEventTypeEnum> fromCode(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        String trimmed = code.trim();
        for (ChannelTaskEventTypeEnum item : values()) {
            if (item.code.equalsIgnoreCase(trimmed)) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }
}
