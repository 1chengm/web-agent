package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 更新用户账号启停状态请求入参。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
public class UpdateUserStatusRequest {

    private Long userId;

    /**
     * 目标状态：{@code 1}=正常，{@code 0}=禁用。
     */
    private Short status;
}
