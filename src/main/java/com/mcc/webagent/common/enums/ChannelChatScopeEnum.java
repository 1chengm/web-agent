package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * 渠道会话场景作用域枚举（私聊 DM / 群聊 GROUP）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public enum ChannelChatScopeEnum {

    /**
     * 私聊（Direct Message，亦作为 Web 工作台默认作用域）。
     */
    DM("dm"),

    /**
     * 群聊（Group Chat，归属系统群服务号且强制长期记忆隔离）。
     */
    GROUP("group");

    private final String code;

    ChannelChatScopeEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean matches(String value) {
        return value != null && code.equalsIgnoreCase(value.trim());
    }

    /**
     * 按作用域编码（大小写不敏感）解析枚举。
     */
    public static Optional<ChannelChatScopeEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (ChannelChatScopeEnum scope : values()) {
            if (scope.code.equals(normalized)) {
                return Optional.of(scope);
            }
        }
        return Optional.empty();
    }
}
