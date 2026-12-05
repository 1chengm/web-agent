package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * Slow Path 轻量 Router 模型输出的意图动作枚举（模型仅提议，由程序确定性核心裁决）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public enum ChannelIntentActionEnum {

    /**
     * 日常对话、追问前文或讨论方案，直通当前窗口常驻主干 {@code CHAT} 会话。
     */
    DIRECT_CHAT("DIRECT_CHAT"),

    /**
     * 开启全新的 PPT 创作任务分支与新任务卡。
     */
    START_PPT("START_PPT"),

    /**
     * 开启全新的 Web 应用构建任务分支与新任务卡。
     */
    START_WEB_APP("START_WEB_APP"),

    /**
     * 续接并修改窗口账本中已存在的指定任务分支（须匹配合法 {@code taskSeq}）。
     */
    CONTINUE_TASK("CONTINUE_TASK"),

    /**
     * 同步发布窗口账本中已存在的指定 Web 应用任务分支。
     */
    PUBLISH_WEB_APP("PUBLISH_WEB_APP"),

    /**
     * 多个同类型候选任务指代模糊，需向用户反问澄清目标编号。
     */
    CLARIFY("CLARIFY");

    private final String code;

    ChannelIntentActionEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean matches(String raw) {
        return raw != null && code.equalsIgnoreCase(raw.trim());
    }

    /**
     * 按动作编码（大小写不敏感）解析意图动作枚举。
     */
    public static Optional<ChannelIntentActionEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (ChannelIntentActionEnum item : values()) {
            if (item.code.equals(normalized)) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }
}
