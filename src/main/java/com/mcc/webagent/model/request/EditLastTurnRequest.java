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

    /**
     * 是否开启模型深度思考（默认 {@code true}）。
     */
    private Boolean enableThinking;

    /**
     * 是否开启模型内置联网搜索与网页抓取（默认 {@code true}）。
     */
    private Boolean enableWebSearch;

    /**
     * 可选指定本轮使用的模型引用（{@code "platform"} 或 {@code "provider:{id}:{modelId}"}；留空继承用户默认偏好）。
     */
    private String modelRef;
}
