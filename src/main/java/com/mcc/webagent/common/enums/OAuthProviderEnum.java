package com.mcc.webagent.common.enums;

import java.util.Locale;

/**
 * 第三方 OAuth 具体授权渠道枚举。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public enum OAuthProviderEnum {

    /**
     * GitHub OAuth Apps。
     */
    GITHUB(OAuthProviderFamilyEnum.GITHUB, "github", "GITHUB"),

    /**
     * QQ 互联网站应用 OAuth 2.0。
     */
    QQ(OAuthProviderFamilyEnum.QQ, "qq", "QQ");

    private final OAuthProviderFamilyEnum family;
    private final String pathSegment;
    private final String code;

    OAuthProviderEnum(OAuthProviderFamilyEnum family, String pathSegment, String code) {
        this.family = family;
        this.pathSegment = pathSegment;
        this.code = code;
    }

    public OAuthProviderFamilyEnum getFamily() {
        return family;
    }

    public String getPathSegment() {
        return pathSegment;
    }

    public String getCode() {
        return code;
    }

    public static OAuthProviderEnum fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (OAuthProviderEnum value : values()) {
            if (value.code.equals(normalized) || value.pathSegment.equalsIgnoreCase(normalized)) {
                return value;
            }
        }
        return null;
    }
}
