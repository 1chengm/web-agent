package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 注销账号请求入参：需重复输入密码以二次确认身份。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class DeleteUserRequest {

    /**
     * 当前账号的登录密码，用于二次身份校验。
     */
    private String password;
}
