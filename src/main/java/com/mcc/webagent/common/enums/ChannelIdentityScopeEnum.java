package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * IM 渠道外部身份作用域枚举：
 * <ul>
 *   <li>{@code unified}：同应用下跨私聊与群聊统一身份（如飞书 {@code open_id}）</li>
 *   <li>{@code dm}：私聊维度独立身份（如 QQ 机器人 {@code user_openid}）</li>
 *   <li>{@code group_member}：群成员维度独立身份（如 QQ 机器人 {@code member_openid}）</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-05
 */
public enum ChannelIdentityScopeEnum {

    /**
     * 应用内全局统一身份（如飞书 open_id）。
     */
    UNIFIED("unified"),

    /**
     * 私聊维度身份（如 QQ user_openid）。
     */
    DM("dm"),

    /**
     * 群聊成员维度身份（如 QQ member_openid）。
     */
    GROUP_MEMBER("group_member");

    private final String code;

    ChannelIdentityScopeEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean matches(String value) {
        return value != null && code.equalsIgnoreCase(value.trim());
    }

    /**
     * 按身份作用域编码（大小写不敏感）解析枚举。
     */
    public static Optional<ChannelIdentityScopeEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (ChannelIdentityScopeEnum scope : values()) {
            if (scope.code.equals(normalized)) {
                return Optional.of(scope);
            }
        }
        return Optional.empty();
    }
}
