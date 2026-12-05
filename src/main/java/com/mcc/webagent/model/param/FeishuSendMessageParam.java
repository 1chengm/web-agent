package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 飞书开放平台出站消息发送参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeishuSendMessageParam {

    /**
     * 优先用于 {@code replyMessage} 的父消息 ID（{@code om_xxx}）；为空时回退 {@code createMessage}。
     */
    private String replyToMessageId;

    /**
     * 回退发送目标 ID（飞书 {@code chat_id} 或 {@code open_id}）。
     */
    private String chatId;

    /**
     * 飞书消息类型（如 {@code text} / {@code file}）。
     */
    private String msgType;

    /**
     * 飞书协议 JSON 字符串内容（如 {@code {"text":"..."}} 或 {@code {"file_key":"..."}}）。
     */
    private String contentJson;

    /**
     * 纯文本快捷字段（当 {@code msgType} 为 {@code text} 且 {@code contentJson} 为空时由出站客户端自动序列化）。
     */
    private String text;

    /**
     * 构造纯文本回复参数对象。
     */
    public static FeishuSendMessageParam forText(String replyToMessageId, String chatId, String text) {
        return FeishuSendMessageParam.builder()
                .replyToMessageId(replyToMessageId)
                .chatId(chatId)
                .msgType("text")
                .text(text)
                .build();
    }
}
