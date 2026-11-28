package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 编辑最后一条用户提问并重新生成回答的请求入参。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
public class EditLastTurnRequest {

    /**
     * 目标会话主键 ID。
     */
    private Long conversationId;

    /**
     * 可选待编辑的用户消息 ID（传入时用于并发一致性校验，确保其确为最后一条用户消息）。
     */
    private Long messageId;

    /**
     * 修改后的新提问文本内容。
     */
    private String content;
}
