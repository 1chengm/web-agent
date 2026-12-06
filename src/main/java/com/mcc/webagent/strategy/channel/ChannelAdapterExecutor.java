package com.mcc.webagent.strategy.channel;

import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * IM 多渠道出站策略路由执行器：按 {@link ChannelTypeEnum} 路由并基于 {@link WebAgentProperties.Channel}
 * 唯一配置真源校验渠道启用态。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class ChannelAdapterExecutor {

    private final List<ChannelAdapterStrategy> strategyList;
    private final WebAgentProperties properties;

    private volatile Map<ChannelTypeEnum, ChannelAdapterStrategy> strategyIndex;

    /**
     * 查找已注册的渠道策略实现（不校验是否启用）。
     */
    public Optional<ChannelAdapterStrategy> findStrategy(ChannelTypeEnum channelType) {
        if (channelType == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(getStrategyIndex().get(channelType));
    }

    /**
     * 解析并校验目标渠道已注册且已启用配置；未注册或未启用时抛出 {@link ErrorCodeEnum#CHANNEL_UNSUPPORTED}。
     */
    public ChannelAdapterStrategy resolveEnabled(ChannelTypeEnum channelType) {
        ChannelAdapterStrategy strategy = findStrategy(channelType).orElse(null);
        if (strategy == null || properties == null || !properties.getChannel().isChannelEnabled(channelType)) {
            throw BusinessException.of(ErrorCodeEnum.CHANNEL_UNSUPPORTED);
        }
        return strategy;
    }

    private Map<ChannelTypeEnum, ChannelAdapterStrategy> getStrategyIndex() {
        Map<ChannelTypeEnum, ChannelAdapterStrategy> current = this.strategyIndex;
        if (current != null) {
            return current;
        }
        Map<ChannelTypeEnum, ChannelAdapterStrategy> map = new EnumMap<>(ChannelTypeEnum.class);
        if (strategyList != null) {
            for (ChannelAdapterStrategy strategy : strategyList) {
                if (strategy != null && strategy.channelType() != null) {
                    map.put(strategy.channelType(), strategy);
                }
            }
        }
        Map<ChannelTypeEnum, ChannelAdapterStrategy> immutable = Map.copyOf(map);
        this.strategyIndex = immutable;
        return immutable;
    }
}
