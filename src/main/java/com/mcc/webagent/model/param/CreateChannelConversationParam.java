package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 内部创建外部 IM 渠道会话参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateChannelConversationParam {

    /**
     * 会话归属用户 ID（私聊为已绑定用户本人，群聊为系统群服务账号 ID）。
     */
    private Long ownerUserId;

    /**
     * 目标交互模式枚举（默认 {@link AgentModeEnum#CHAT}）。
     */
    private AgentModeEnum mode;

    /**
     * 会话初始标题。
     */
    private String title;

    /**
     * 来源渠道枚举（如 {@link ChannelTypeEnum#FEISHU} / {@link ChannelTypeEnum#QQ_BOT}）。
     */
    private ChannelTypeEnum sourceChannel;

    /**
     * 来源作用域枚举（{@link ChannelChatScopeEnum#DM} / {@link ChannelChatScopeEnum#GROUP}）。
     */
    private ChannelChatScopeEnum sourceScope;

    /**
     * AgentScope 隔离记忆域键（群聊必填 {@code group:{channel}:{groupId}}，私聊可空并回退 {@code ownerUserId}）。
     */
    private String agentUserKey;
}
