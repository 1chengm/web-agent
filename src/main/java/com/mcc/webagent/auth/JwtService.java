package com.mcc.webagent.auth;

import org.springframework.http.ResponseCookie;

import java.util.Optional;

/**
 * JWT 令牌签发、验签、Redis 会话状态维护与认证 Cookie 构造服务接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public interface JwtService {

    /**
     * 已签发令牌封装对象。
     *
     * @param token      签名后的 JWT 字符串
     * @param jti        写入 Redis 会话键的唯一 JWT ID
     * @param ttlSeconds 令牌有效期（秒）
     */
    record IssuedToken(String token, String jti, long ttlSeconds) {
    }

    /**
     * 签发带 HS256 签名的 JWT，并在 Redis 中写入活跃会话记录。
     *
     * @param userId   用户主键 ID
     * @param username 登录用户名
     * @return 已签发令牌描述对象
     */
    IssuedToken issueToken(Long userId, String username);

    /**
     * 校验 JWT 签名及有效期，并核对 Redis 中对应会话仍处于活跃状态。
     *
     * @param token 原始 JWT 字符串
     * @return 校验通过返回用户主体信息，否则返回空
     */
    Optional<AuthenticatedUser> verifyAndLoadSession(String token);

    /**
     * 仅解析并校验 JWT 签名及有效期，不查询 Redis 会话。
     *
     * @param token 原始 JWT 字符串
     * @return 解析出的用户主体信息
     */
    Optional<AuthenticatedUser> parseToken(String token);

    /**
     * 通过删除 Redis 会话键吊销指定令牌。
     *
     * @param jti JWT 唯一标识
     */
    void revokeSession(String jti);

    /**
     * 吊销指定用户的全部活跃会话（账号注销、强制下线等场景）。
     *
     * @param userId 用户主键 ID
     */
    void revokeUserSessions(Long userId);

    /**
     * 获取当前配置的认证 Cookie 名称。
     *
     * @return Cookie 名称
     */
    String getCookieName();

    /**
     * 构造登录成功后下发的 {@code Set-Cookie} 响应头对象。
     *
     * @param token      JWT 字符串
     * @param ttlSeconds Cookie 最大存活时间（秒）
     * @return HttpOnly + SameSite=Lax Cookie 对象
     */
    ResponseCookie buildAuthCookie(String token, long ttlSeconds);

    /**
     * 构造登出时用于清除认证 Cookie 的过期 {@code Set-Cookie} 对象。
     *
     * @return 立即失效的 Cookie 对象
     */
    ResponseCookie buildClearCookie();
}
