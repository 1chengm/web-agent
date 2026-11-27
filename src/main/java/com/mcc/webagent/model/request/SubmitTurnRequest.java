package com.mcc.webagent.model.request;

import lombok.Data;

import java.util.List;

/**
 * 提交对话轮次请求入参。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class SubmitTurnRequest {

    /**
     * 目标会话主键 ID。
     */
    private Long conversationId;

    /**
     * 用户输入的提示文本内容。
     */
    private String content;

    /**
     * M4 预留字段：可选附件产物 ID 列表。
     */
    private List<Long> attachmentIds;
}
