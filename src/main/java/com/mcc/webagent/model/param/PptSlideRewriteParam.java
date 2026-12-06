package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Agent 对话式单页改稿业务参数对象。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PptSlideRewriteParam {

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * 目标会话 ID。
     */
    private Long conversationId;

    /**
     * 要重写的目标页码（从 1 开始）。
     */
    private Integer pageIndex;

    /**
     * 具体的单页内容改写或版式调整要求。
     */
    private String instruction;
}
