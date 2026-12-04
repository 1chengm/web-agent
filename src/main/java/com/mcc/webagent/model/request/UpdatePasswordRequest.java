package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 已登录用户设置初始密码或修改密码请求入参。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
public class UpdatePasswordRequest {

    /**
     * 原密码（无密码的纯 OAuth 用户首次设密码时可空）。
     */
    private String oldPassword;

    /**
     * 新密码（6-128 个字符）。
     */
    private String newPassword;
}
