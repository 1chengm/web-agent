package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 用户认证通用传输对象（注册与登录复用）。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserAuthDTO {

    /**
     * 用户名（1-64 个字符，全局唯一）。
     */
    private String username;

    /**
     * 原始登录/注册密码（1-128 个字符）。
     */
    private String password;
}
