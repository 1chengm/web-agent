package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 会话列表分页查询参数对象。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ConversationPageParam {

    /**
     * 当前认证用户主键 ID。
     */
    private Long userId;

    /**
     * 页码（从 1 开始，可选）。
     */
    private Integer page;

    /**
     * 每页条数（可选）。
     */
    private Integer size;
}
