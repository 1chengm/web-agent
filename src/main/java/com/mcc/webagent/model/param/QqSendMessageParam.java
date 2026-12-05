package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * QQ 开放平台 OpenAPI v2 出站消息发送参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QqSendMessageParam {

    /**
     * 目标会话作用域（{@link ChannelChatScopeEnum#DM} 走单聊接口，{@link ChannelChatScopeEnum#GROUP} 走群聊接口）。
     */
    private ChannelChatScopeEnum chatScope;

    /**
     * 目标接收者 ID（私聊填 {@code user_openid}，群聊填 {@code group_openid}）。
     */
    private String targetId;

    /**
     * 文本正文内容。
     */
    private String content;

    /**
     * QQ 消息类型：0=纯文本，2=Markdown，7=富媒体（文件/图片等）。
     */
    @Builder.Default
    private int msgType = 0;

    /**
     * 被动回复锚点 {@code msg_id}（必填以享受被动回复通道）。
     */
    private String msgId;

    /**
     * 同 {@code msg_id} 下的递增序号（可空；为空时由 {@code QqBotHttpClient#nextMsgSeq} 自动递增）。
     */
    private Integer msgSeq;

    /**
     * 富媒体载体（{@code msg_type=7} 时填 {@code {"file_info": "..."}}）。
     */
    private Map<String, Object> media;
}
