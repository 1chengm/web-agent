package com.mcc.webagent.model.vo;

import lombok.Data;

/**
 * 注销账号响应视图对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class DeleteUserVO {

    /**
     * 被注销的用户主键 ID。
     */
    private Long userId;

    /**
     * 是否已完成注销（账号已禁用且会话已吊销）。
     */
    private Boolean deleted;
}