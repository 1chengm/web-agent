package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * IM 聊天窗口与活跃会话指针读写参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelChatBindingParam {

    private String channelType;

    private String appId;

    private String chatScope;

    private String externalChatId;

    private Long ownerUserId;

    private Long activeConversationId;

    private Long trunkConversationId;

    /**
     * 构造私聊（DM）窗口指针定位参数（用于换绑/解绑时物理清理旧 DM 指针）。
     */
    public static ChannelChatBindingParam forDm(String channelType, String appId, String externalUserId) {
        return ChannelChatBindingParam.builder()
                .channelType(channelType)
                .appId(appId != null ? appId : "")
                .chatScope(ChannelChatScopeEnum.DM.getCode())
                .externalChatId(externalUserId)
                .build();
    }
}
