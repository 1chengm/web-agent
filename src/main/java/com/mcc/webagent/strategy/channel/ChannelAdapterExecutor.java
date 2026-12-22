package com.mcc.webagent.strategy.channel;

import com.mcc.webagent.channel.util.ImPlainTextFormatter;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * IM 多渠道策略执行器：构造期将全部 {@link ChannelAdapterStrategy} 编译为不可变 {@link Map}，
 * 按 {@link ChannelTypeEnum} O(1) 路由并统一承接文本回复发送。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Slf4j
@Component
public class ChannelAdapterExecutor {

    private final Map<ChannelTypeEnum, ChannelAdapterStrategy> strategies;

    public ChannelAdapterExecutor(List<ChannelAdapterStrategy> strategyList) {
        Map<ChannelTypeEnum, ChannelAdapterStrategy> map = new EnumMap<>(ChannelTypeEnum.class);
        if (strategyList != null) {
            for (ChannelAdapterStrategy strategy : strategyList) {
                if (strategy != null && strategy.channelType() != null) {
                    map.put(strategy.channelType(), strategy);
                }
            }
        }
        this.strategies = Map.copyOf(map);
    }

    /**
     * 按渠道类型查找已注册的策略实现。
     */
    public Optional<ChannelAdapterStrategy> findStrategy(ChannelTypeEnum channelType) {
        if (channelType == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(strategies.get(channelType));
    }

    /**
     * 向入站来源发送纯文本回复（自动经 {@link ImPlainTextFormatter} 清洗残留 Markdown 语法；
     * 出站网络异常捕获打告警，不阻断主流程或异步回调）。
     */
    public void replyText(ChannelInboundMessageDTO inbound, String text) {
        if (inbound == null || inbound.getChannelType() == null) {
            return;
        }
        ChannelAdapterStrategy strategy = strategies.get(inbound.getChannelType());
        if (strategy == null) {
            return;
        }
        String plainText = ImPlainTextFormatter.format(text);
        try {
            strategy.sendTextReply(ChannelOutboundReplyDTO.fromInbound(inbound, plainText));
        } catch (Exception e) {
            log.warn("发送 IM 回复失败（已捕获不中断主流程）：channel={}, scope={}, msgId={}, error={}",
                    inbound.getChannelType().getCode(),
                    inbound.getChatScope() != null ? inbound.getChatScope().getCode() : "unknown",
                    inbound.getMessageId(),
                    e.getMessage());
        }
    }
}
