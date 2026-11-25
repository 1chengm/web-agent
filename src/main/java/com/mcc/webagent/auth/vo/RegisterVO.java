package com.mcc.webagent.auth.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 用户注册响应 VO。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class RegisterVO {

    /**
     * 注册成功的用户信息。
     */
    private UserVO user;
}
