package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 会话模式升级派生（Promote）请求入参：仅支持从 {@code chat} 单向升级至 {@code web_app} 或 {@code ppt}。
 *
 * @author mcc
 * @since 2026-11-30
 */
@Data
public class PromoteConversationRequest {

    /**
     * 目标模式编码（必填，仅允许 {@code web_app} 或 {@code ppt}）。
     */
    private String targetMode;

    /**
     * 可选锚点消息 ID；为空时默认继承源 {@code chat} 会话截至最新一条消息的完整上下文。
     */
    private Long forkFromMessageId;
}
