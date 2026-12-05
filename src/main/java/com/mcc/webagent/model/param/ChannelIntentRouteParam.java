package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Slow Path 轻量意图路由调用入参对象（包含当前消息、主干近期消息、窗口近期任务账本与聊天场景）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelIntentRouteParam {

    /**
     * 当前用户入站纯文本。
     */
    private String userText;

    /**
     * 主干 {@code CHAT} 会话近期消息（按时间正序）。
     */
    private List<ChatMessagePO> recentTrunkMessages;

    /**
     * 当前聊天窗口最近若干条活跃任务账本记录。
     */
    private List<ChannelTaskPO> recentTasks;

    /**
     * 聊天作用域（{@code DM} / {@code GROUP}）。
     */
    private ChannelChatScopeEnum chatScope;
}
