package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * 模型槽位支持的大模型提供方标识枚举。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum ModelProviderEnum {

    /**
     * 阿里云百炼 DashScope 原生 SDK 提供方。
     */
    DASHSCOPE("dashscope"),

    /**
     * OpenAI 兼容 HTTP Chat Completions 协议提供方。
     */
    OPENAI("openai");

    private final String code;

    ModelProviderEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    /**
     * 忽略大小写解析模型提供方枚举。
     *
     * @param raw 提供方编码
     * @return 匹配的枚举
     */
    public static Optional<ModelProviderEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (ModelProviderEnum provider : values()) {
            if (provider.code.equals(normalized)) {
                return Optional.of(provider);
            }
        }
        return Optional.empty();
    }
}
