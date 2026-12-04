package com.mcc.webagent.service;

import com.mcc.webagent.model.request.OAuthCallbackRequest;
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

    /**
     * 构造公开登录态 OAuth 授权跳转 URL 并签发一次性 Redis {@code state}。
     *
     * @param provider    第三方渠道标识（如 {@code github}）
     * @param rawRedirect 可选站内相对回调跳转路径
     * @return 授权链接与 state 视图
     */
    OAuthAuthorizeVO createLoginAuthorizeUrl(String provider, String rawRedirect);

    /**
     * 构造已登录态绑定第三方账号的授权跳转 URL，{@code state} 绑定当前 {@code userId}。
     *
     * @param userId   当前登录用户 ID
     * @param provider 第三方渠道标识
     * @return 授权链接与 state 视图
     */
    OAuthAuthorizeVO createBindAuthorizeUrl(Long userId, String provider);

    /**
     * 处理 OAuth 回调：原子消费 {@code state}，按 {@code LOGIN} 或 {@code BIND} 执行对应业务决策流。
     *
     * @param provider      第三方渠道标识
     * @param request       前端提交的 {@code { code, state }}
     * @param currentUserId 当前请求 JWT 解析出的用户 ID（未登录时为 {@code null}）
     * @return 回调处理结果（仅 {@code LOGIN} 包含 {@code auth}）
     */
    OAuthCallbackVO handleCallback(String provider, OAuthCallbackRequest request, Long currentUserId);

    /**
     * 解绑当前登录用户的第三方账号（逻辑删除 + 防锁死校验）。
     *
     * @param userId   当前登录用户 ID
     * @param provider 第三方渠道标识
     * @return 解绑后的最新用户资料视图
     */
    UserVO unbind(Long userId, String provider);
}
