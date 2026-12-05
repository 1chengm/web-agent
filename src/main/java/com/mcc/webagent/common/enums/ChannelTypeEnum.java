package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * 会话与消息来源渠道类型枚举（含 Web 工作台、飞书、QQ 机器人及预留 Telegram 扩展位）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public enum ChannelTypeEnum {

    /**
     * Web 工作台渠道。
     */
    WEB("web"),

    /**
     * 飞书机器人渠道（官方长连接 WebSocket）。
     */
    FEISHU("feishu"),

    /**
     * QQ 开放平台机器人渠道（WebSocket Gateway + OpenAPI v2）。
     */
    QQ_BOT("qq_bot"),

    /**
     * Telegram 机器人渠道（预留扩展位）。
     */
    TELEGRAM("telegram");

    private final String code;

    ChannelTypeEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    /**
     * 判断是否为外部 IM 渠道（非 Web 工作台）。
     */
    public boolean isImChannel() {
        return this != WEB;
    }

    public boolean matches(String value) {
        return value != null && code.equalsIgnoreCase(value.trim());
    }

    /**
     * 按渠道编码（大小写不敏感）解析渠道枚举。
     */
    public static Optional<ChannelTypeEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (ChannelTypeEnum type : values()) {
            if (type.code.equals(normalized)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
