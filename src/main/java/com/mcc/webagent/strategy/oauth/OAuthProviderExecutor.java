package com.mcc.webagent.strategy.oauth;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.exception.BusinessException;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 第三方 OAuth 策略路由执行器：按渠道编码解析并校验对应 {@link OAuthProviderStrategy} 是否启用。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
public class OAuthProviderExecutor {

    private final Map<OAuthProviderEnum, OAuthProviderStrategy> strategies;

    public OAuthProviderExecutor(List<OAuthProviderStrategy> strategyList) {
        Map<OAuthProviderEnum, OAuthProviderStrategy> map = new EnumMap<>(OAuthProviderEnum.class);
        if (strategyList != null) {
            for (OAuthProviderStrategy strategy : strategyList) {
                if (strategy != null && strategy.provider() != null) {
                    map.put(strategy.provider(), strategy);
                }
            }
        }
        this.strategies = Map.copyOf(map);
    }

    /**
     * 解析渠道枚举；未识别时抛出 400。
     */
    public OAuthProviderEnum parseProvider(String providerCode) {
        OAuthProviderEnum provider = OAuthProviderEnum.fromCode(providerCode);
        if (provider == null) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_PROVIDER_UNSUPPORTED);
        }
        return provider;
    }

    /**
     * 解析并校验目标渠道已注册且已启用配置。
     */
    public OAuthProviderStrategy resolveEnabled(String providerCode) {
        OAuthProviderEnum provider = parseProvider(providerCode);
        OAuthProviderStrategy strategy = strategies.get(provider);
        if (strategy == null || !strategy.isEnabled()) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_PROVIDER_UNSUPPORTED);
        }
        return strategy;
    }
}
