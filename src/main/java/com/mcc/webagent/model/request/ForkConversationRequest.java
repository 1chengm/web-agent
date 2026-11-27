package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 派生会话请求入参。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class ForkConversationRequest {

    /**
     * 派生后目标会话的模式编码（{@code chat} 或 {@code web_app}）。
     */
    private String targetMode;
}
