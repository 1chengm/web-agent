package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/**
 * 用户已绑定的第三方 OAuth 账号视图对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OAuthBindingVO {

    private String provider;

    private String providerUsername;

    private String providerNickname;

    private String providerAvatar;

    private OffsetDateTime boundAt;
}
