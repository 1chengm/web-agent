package com.mcc.webagent.common.enums;

import lombok.Getter;

import java.util.Locale;

/**
 * 通用计量资源编码枚举：
 * 首期为 {@link #LLM_TOKEN}，后续扩展生图次数、沙箱时长等资源直接追加枚举即可复用全部配额表与服务。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Getter
public enum QuotaResourceEnum {

    /**
     * 平台大模型 Token 配额。
     */
    LLM_TOKEN("LLM_TOKEN", "模型 Token");

    private final String code;
    private final String label;

    QuotaResourceEnum(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /**
     * 规范化资源编码（留空时回退默认 {@link #LLM_TOKEN}，非空则去空白并转大写）。
     */
    public static String normalizeCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return LLM_TOKEN.code;
        }
        return raw.trim().toUpperCase(Locale.ROOT);
    }
}
