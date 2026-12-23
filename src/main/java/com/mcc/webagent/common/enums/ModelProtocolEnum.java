package com.mcc.webagent.common.enums;

import lombok.Getter;

import java.util.Locale;
import java.util.Optional;

/**
 * 用户自定义模型供应商 API 协议枚举（第一版支持 OpenAI 兼容与 Anthropic Messages）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Getter
public enum ModelProtocolEnum {

    /**
     * OpenAI Chat Completions 兼容协议。
     */
    OPENAI_COMPAT("OPENAI_COMPAT", "OpenAI Chat Completions"),

    /**
     * Anthropic Messages 协议。
     */
    ANTHROPIC("ANTHROPIC", "Anthropic Messages");

    private final String code;
    private final String label;

    ModelProtocolEnum(String code, String label) {
        this.code = code;
        this.label = label;
    }

    public static Optional<ModelProtocolEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (ModelProtocolEnum protocol : values()) {
            if (protocol.code.equals(normalized) || protocol.name().equals(normalized)) {
                return Optional.of(protocol);
            }
        }
        if ("OPENAI".equals(normalized) || "OPENAI-COMPAT".equals(normalized)) {
            return Optional.of(OPENAI_COMPAT);
        }
        return Optional.empty();
    }
}
