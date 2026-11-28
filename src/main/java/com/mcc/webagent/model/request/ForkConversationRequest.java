package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 分叉派生会话请求入参。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class ForkConversationRequest {

    /**
     * 可选目标会话模式编码（{@code chat} 或 {@code web_app}）；为空时默认继承源会话模式。
     */
    private String targetMode;

    /**
     * 可选分叉锚点消息 ID；为空时默认从源会话最新一条消息分叉。
     */
    private Long forkFromMessageId;
}
