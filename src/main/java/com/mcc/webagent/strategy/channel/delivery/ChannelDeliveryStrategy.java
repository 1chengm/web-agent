package com.mcc.webagent.strategy.channel.delivery;

import com.mcc.webagent.common.enums.AgentModeEnum;

/**
 * IM 轮次终态按模式交付策略接口：
 * 隔离 {@code CHAT} / {@code WEB_APP} / {@code PPT} 各自的产物渲染、文件传输与任务里程碑落盘逻辑，
 * 消除 {@code deliverTurnCompletion} 中的模式 {@code if/else} 分发。
 *
 * @author web-agent
 * @since 2026-12-06
 */
public interface ChannelDeliveryStrategy {

    AgentModeEnum mode();

    void deliver(ChannelDeliveryContext ctx);
}
