package com.mcc.webagent.common.enums;

/**
 * 第三方 OAuth 平台生态族枚举（用于预留跨应用 union_id 归属）。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public enum OAuthProviderFamilyEnum {

    GITHUB("GITHUB"),
    GITEE("GITEE"),
    WECHAT("WECHAT"),
    FEISHU("FEISHU"),
    QQ("QQ");

    private final String code;

    OAuthProviderFamilyEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
