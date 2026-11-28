package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * 单页 PPT 幻灯片生成状态枚举。
 *
 * @author web-agent
 * @since 2026-11-28
 */
public enum PptSlideStatusEnum {

    /**
     * 尚未开始或等待续做。
     */
    PENDING("PENDING"),

    /**
     * 正常生成并通过布局质检。
     */
    READY("READY"),

    /**
     * 经自纠后仍异常，已安全降级为纯文本/要点兜底布局。
     */
    FALLBACK("FALLBACK"),

    /**
     * 本次执行失败，下次续做可重试。
     */
    FAILED("FAILED");

    private final String code;

    PptSlideStatusEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean matches(String value) {
        return value != null && code.equalsIgnoreCase(value.trim());
    }

    public static Optional<PptSlideStatusEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (PptSlideStatusEnum status : values()) {
            if (status.code.equals(normalized)) {
                return Optional.of(status);
            }
        }
        return Optional.empty();
    }
}
