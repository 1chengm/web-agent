package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 会话历史消息游标查询参数对象。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class MessageQueryParam {

    /**
     * 当前认证用户主键 ID。
     */
    private Long userId;

    /**
     * 目标会话主键 ID。
     */
    private Long conversationId;

    /**
     * 向上翻页锚点消息 ID（可选）。
     */
    private Long beforeId;

    /**
     * 拉取条数上限（可选）。
     */
    private Integer limit;
}
