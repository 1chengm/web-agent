package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 第三方 OAuth 回调处理参数对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OAuthCallbackParam {

    private String provider;

    private String code;

    private String state;

    private Long currentUserId;
}
