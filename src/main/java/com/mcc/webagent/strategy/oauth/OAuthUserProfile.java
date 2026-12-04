package com.mcc.webagent.strategy.oauth;

import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.enums.OAuthProviderFamilyEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 第三方 OAuth 平台返回并标准化后的用户资料值对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OAuthUserProfile {

    private OAuthProviderFamilyEnum providerFamily;

    private OAuthProviderEnum provider;

    private String providerAppId;

    private String providerUserId;

    private String unionId;

    private String username;

    private String nickname;

    private String avatarUrl;

    /**
     * 仅在第三方明确已验证（如 GitHub {@code primary && verified}）时填充标准化小写邮箱，否则为 {@code null}。
     */
    private String email;

    private boolean emailVerified;

    private Map<String, Object> rawProfile;
}
