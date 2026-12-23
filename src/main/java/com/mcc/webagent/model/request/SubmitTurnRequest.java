package com.mcc.webagent.model.request;

import com.mcc.webagent.model.dto.VisualSelectionDTO;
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
     * 可选参考文档附件产物 ID 列表。
     */
    private List<Long> attachmentIds;

    /**
     * 可选可视化画布点选目标列表（WebApp 元素或 PPT 块，服务端最多保留 5 项）。
     */
    private List<VisualSelectionDTO> selections;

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
