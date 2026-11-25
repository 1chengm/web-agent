package com.mcc.webagent.auth;

/**
 * 已通过鉴权的当前登录用户主体信息。
 *
 * @param id       用户主键 ID
 * @param username 登录用户名
 * @param jti      JWT 唯一会话标识
 * @author web-agent
 * @since 2026-11-24
 */
public record AuthenticatedUser(Long id, String username, String jti) {
}
