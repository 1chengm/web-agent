package com.mcc.webagent.service;

import com.mcc.webagent.model.param.OAuthCallbackParam;
import com.mcc.webagent.model.vo.OAuthAuthorizeVO;
import com.mcc.webagent.model.vo.OAuthCallbackVO;
import com.mcc.webagent.model.vo.UserVO;

/**
 * 第三方 OAuth 2.0 授权登录、静默注册、双验证自动合并、账号绑定与解绑业务服务接口。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public interface OAuthService {

    OAuthAuthorizeVO createLoginAuthorizeUrl(String provider, String rawRedirect);

    OAuthAuthorizeVO createBindAuthorizeUrl(Long userId, String provider);

    OAuthCallbackVO handleCallback(OAuthCallbackParam param);

    UserVO unbind(Long userId, String provider);
}
