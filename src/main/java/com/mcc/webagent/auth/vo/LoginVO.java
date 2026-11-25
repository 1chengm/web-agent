package com.mcc.webagent.auth.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 用户登录响应 VO。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class LoginVO {

    /**
     * 签发后的 JWT 访问令牌。
     */
    private String token;

    /**
     * 当前登录用户公开信息。
     */
    private UserVO user;
}
