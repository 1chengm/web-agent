package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 创建会话请求入参。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class CreateConversationRequest {

    /**
     * 目标会话模式编码（{@code chat} 或 {@code web_app}）。
     */
    private String mode;

    /**
     * 可选的初始会话标题。
     */
    private String title;
}
