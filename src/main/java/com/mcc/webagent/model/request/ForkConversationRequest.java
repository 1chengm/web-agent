package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 同模式会话分支（Fork）请求入参：仅在同一模式下创建分支对话，不改变会话模式。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class ForkConversationRequest {

    /**
     * 可选分叉锚点消息 ID；为空时默认从源会话最新一条消息分叉。
     */
    private Long forkFromMessageId;
}
