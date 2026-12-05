package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 会话增量消息查询参数对象（查询 {@code id > afterMessageId} 的最新若干条消息并按时间正序返回）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MessageDeltaQueryParam {

    private Long conversationId;

    private Long afterMessageId;

    private int limit;

    /**
     * 构造增量消息查询参数。
     */
    public static MessageDeltaQueryParam of(Long conversationId, Long afterMessageId, int limit) {
        return MessageDeltaQueryParam.builder()
                .conversationId(conversationId)
                .afterMessageId(afterMessageId)
                .limit(limit)
                .build();
    }
}
