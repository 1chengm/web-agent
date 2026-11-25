package com.mcc.webagent.auth;

import com.mcc.webagent.auth.dto.LoginRequestDTO;
import com.mcc.webagent.auth.dto.RegisterRequestDTO;
import com.mcc.webagent.auth.vo.LoginVO;
import com.mcc.webagent.auth.vo.RegisterVO;

/**
 * 用户注册、登录与登出业务服务接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public interface AuthService {

    /**
     * 登录成功结果封装，包含对外返回的视图对象和用于生成 Cookie 的令牌元数据。
     *
     * @param response    登录响应 VO
     * @param issuedToken 已签发令牌描述对象
     */
    record LoginResult(LoginVO response, JwtService.IssuedToken issuedToken) {
    }

    /**
     * 注册新用户账号。
     *
     * @param request 注册凭据入参 DTO
     * @return 新建用户响应视图对象
     */
    RegisterVO register(RegisterRequestDTO request);

    /**
     * 校验用户凭据并签发活跃 Redis JWT 会话。
     *
     * @param request 登录凭据入参 DTO
     * @return 登录结果（含令牌与用户信息）
     */
    LoginResult login(LoginRequestDTO request);

    /**
     * 吊销请求携带的 Bearer 令牌与 Cookie 令牌对应的活跃会话。
     *
     * @param bearerToken 可选 Bearer 令牌
     * @param cookieToken 可选 Cookie 令牌
     */
    void logout(String bearerToken, String cookieToken);
}
