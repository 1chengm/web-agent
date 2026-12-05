package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;

/**
 * IM 多渠道统一入站消息编排服务接口（由各长连接网关异步派发调用）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public interface ChannelIngressService {

    /**
     * 处理单条标准化 IM 入站消息（幂等去重 → 非文本降级 → 窗口串行锁 → 路由鉴权 → 异步轮次提交与回推）。
     *
     * @param inbound 标准化入站消息 DTO
     */
    void handleInbound(ChannelInboundMessageDTO inbound);
}
