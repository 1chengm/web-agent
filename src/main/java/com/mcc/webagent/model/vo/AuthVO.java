package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 统一认证响应视图对象（注册与登录共用），包含无状态 JWT 令牌与当前用户信息。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AuthVO {

    /**
     * 签发的无状态 JWT 令牌字符串。
     */
    private String token;

    /**
     * 当前认证用户的基本资料视图。
     */
    private UserVO user;
}
