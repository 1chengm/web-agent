package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * IM 统一路由器入参对象：收口文本、场景、权限标志、近期任务/主干消息/事件与入站附件名，
 * 后续扩展引用消息、语音转写等路由信号时调用方签名零改动。
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelRouteParam {

    private String rawText;

    private ChannelChatScopeEnum scope;

    private boolean allowLlmRouter;

    @Builder.Default
    private List<ChannelTaskPO> recentTasks = Collections.emptyList();

    @Builder.Default
    private List<ChatMessagePO> recentTrunkMessages = Collections.emptyList();

    @Builder.Default
    private List<ChannelTaskEventPO> recentEvents = Collections.emptyList();

    @Builder.Default
    private List<String> attachedFilenames = Collections.emptyList();
}
