package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * IM 聊天窗口四元组定位参数对象（用于 {@code channel_task} 窗口级查询与归档）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelTaskWindowParam {

    private String channelType;

    private String appId;

    private String chatScope;

    private String externalChatId;

    /**
     * 构造标准化窗口四元组参数（空 {@code appId} 自动归一化为空字符串）。
     */
    public static ChannelTaskWindowParam of(
            String channelType,
            String appId,
            String chatScope,
            String externalChatId) {
        return ChannelTaskWindowParam.builder()
                .channelType(channelType)
                .appId(appId != null ? appId.trim() : "")
                .chatScope(chatScope)
                .externalChatId(externalChatId)
                .build();
    }
}
