package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 第三方 OAuth 平台标准化用户信息传输对象（DTO）。
 * 字段名与 {@link com.mcc.webagent.model.po.UserOAuthIdentityPO} 严格对齐，支持 {@link com.mcc.webagent.common.util.BeanCopyUtils} 直接拷贝入库。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OAuthUserProfileDTO {

    private String providerFamily;

    private String provider;

    private String providerAppId;

    private String providerUserId;

    private String unionId;

    private String providerUsername;

    private String providerNickname;

    private String providerAvatar;

    private String providerEmail;

    private boolean emailVerified;

    private Map<String, Object> rawProfile;
}
