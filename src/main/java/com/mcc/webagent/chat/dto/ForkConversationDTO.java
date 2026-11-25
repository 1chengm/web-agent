package com.mcc.webagent.chat.dto;

import lombok.Data;

/**
 * 派生会话请求 DTO。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class ForkConversationDTO {

    /**
     * 派生后目标会话的模式编码（{@code chat} 或 {@code web_app}）。
     */
    private String targetMode;
}
