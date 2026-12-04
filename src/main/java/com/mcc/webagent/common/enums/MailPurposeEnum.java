package com.mcc.webagent.common.enums;

import java.util.Locale;

/**
 * 邮箱验证码业务用途枚举（各场景严格隔离，不可混用）。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public enum MailPurposeEnum {

    /**
     * 新用户邮箱注册。
     */
    REGISTER("注册账号", true),

    /**
     * 已注册用户邮箱免密登录。
     */
    LOGIN("免密登录", true),

    /**
     * 忘记密码重置。
     */
    RESET_PASSWORD("重置密码", true),

    /**
     * 已登录用户绑定或换绑邮箱（仅通过鉴权接口触发）。
     */
    BIND_EMAIL("绑定邮箱", false);

    private final String displayName;
    private final boolean publicAllowed;

    MailPurposeEnum(String displayName, boolean publicAllowed) {
        this.displayName = displayName;
        this.publicAllowed = publicAllowed;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean isPublicAllowed() {
        return publicAllowed;
    }

    public static MailPurposeEnum fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        for (MailPurposeEnum value : values()) {
            if (value.name().equals(normalized)) {
                return value;
            }
        }
        return null;
    }
}
