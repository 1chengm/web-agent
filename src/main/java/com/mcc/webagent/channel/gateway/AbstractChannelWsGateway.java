package com.mcc.webagent.channel.gateway;

import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.service.ChannelIngressService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * IM 渠道 WebSocket 长连接入站网关公共基类：
 * 统一托管 Spring {@link SmartLifecycle} 启停状态与异步入站派发，子类只需聚焦协议连接与事件解码。
 *
 * @author web-agent
 * @since 2026-12-06
 */
public abstract class AbstractChannelWsGateway implements SmartLifecycle {

    private static final int LIFECYCLE_PHASE = Integer.MAX_VALUE - 100;

    protected final Logger logger = LoggerFactory.getLogger(getClass());
    protected final AtomicBoolean running = new AtomicBoolean(false);

    @Override
    public final void start() {
        if (!isConfigured()) {
            logger.debug("{}长连接网关未启用或凭据不完整，跳过启动", gatewayName());
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        doStart();
    }

    @Override
    public final void stop() {
        running.set(false);
        doStop();
    }

    @Override
    public final boolean isRunning() {
        return running.get();
    }

    @Override
    public final boolean isAutoStartup() {
        return true;
    }

    @Override
    public final int getPhase() {
        return LIFECYCLE_PHASE;
    }

    protected final void dispatchAsync(ChannelInboundMessageDTO inbound) {
        try {
            channelExecutor().submit(() -> {
                try {
                    ingressService().handleInbound(inbound);
                } catch (Throwable t) {
                    logger.error("异步处理{}入站消息异常：eventId={}, messageId={}, error={}",
                            gatewayName(), inbound.getEventId(), inbound.getMessageId(), t.getMessage(), t);
                }
            });
        } catch (RejectedExecutionException ree) {
            logger.warn("IM 入站分发线程池队列已满，丢弃{}消息：eventId={}, messageId={}",
                    gatewayName(), inbound.getEventId(), inbound.getMessageId());
        }
    }

    protected abstract String gatewayName();

    protected abstract boolean isConfigured();

    protected abstract void doStart();

    protected abstract void doStop();

    protected abstract ChannelIngressService ingressService();

    protected abstract ExecutorService channelExecutor();
}
