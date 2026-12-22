package com.mcc.webagent.strategy.channel.delivery;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * IM 轮次终态交付策略执行器：构造期编译不可变策略索引，统一兜底处理 {@code ERROR} / {@code STOPPED} 异常终态，
 * 正常完成时按 {@link AgentModeEnum} O(1) 路由至对应的 {@link ChannelDeliveryStrategy}。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Component
public class ChannelDeliveryExecutor {

    private final Map<AgentModeEnum, ChannelDeliveryStrategy> strategies;
    private final ChannelTaskManager channelTaskManager;
    private final ChannelAdapterExecutor adapterExecutor;

    public ChannelDeliveryExecutor(
            List<ChannelDeliveryStrategy> strategyList,
            ChannelTaskManager channelTaskManager,
            ChannelAdapterExecutor adapterExecutor) {
        Map<AgentModeEnum, ChannelDeliveryStrategy> map = new EnumMap<>(AgentModeEnum.class);
        if (strategyList != null) {
            for (ChannelDeliveryStrategy strategy : strategyList) {
                if (strategy != null && strategy.mode() != null) {
                    map.put(strategy.mode(), strategy);
                }
            }
        }
        this.strategies = Map.copyOf(map);
        this.channelTaskManager = channelTaskManager;
        this.adapterExecutor = adapterExecutor;
    }

    public void deliver(ChannelDeliveryContext ctx) {
        if (ctx == null || ctx.getResult() == null) {
            return;
        }
        if (ctx.getResult().finalStatus() == TurnStatusEnum.ERROR) {
            channelTaskManager.recordMilestone(ctx.getTask(), ChannelTaskUpdateParam.builder()
                    .conversationId(ctx.getResult().conversationId())
                    .status(ChannelTaskStatusEnum.FAILED.getCode())
                    .latestSummary("任务执行异常")
                    .eventType(ChannelTaskEventTypeEnum.FAILED)
                    .build());
            adapterExecutor.replyText(ctx.getInbound(), "处理请求时出现异常，请稍后重试。");
            return;
        }
        if (ctx.getResult().finalStatus() == TurnStatusEnum.STOPPED) {
            channelTaskManager.recordMilestone(ctx.getTask(), ChannelTaskUpdateParam.builder()
                    .conversationId(ctx.getResult().conversationId())
                    .status(ChannelTaskStatusEnum.STOPPED.getCode())
                    .latestSummary("任务已停止")
                    .eventType(ChannelTaskEventTypeEnum.STOPPED)
                    .build());
            adapterExecutor.replyText(ctx.getInbound(), "当前任务已停止。");
            return;
        }

        AgentModeEnum mode = ctx.getResult().mode() != null ? ctx.getResult().mode() : AgentModeEnum.CHAT;
        ChannelDeliveryStrategy strategy = strategies.getOrDefault(mode, strategies.get(AgentModeEnum.CHAT));
        if (strategy != null) {
            strategy.deliver(ctx);
        }
    }
}
