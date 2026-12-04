package com.mcc.webagent.strategy.mail;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 邮件发信策略路由执行器：按 {@code webagent.mail.provider} 动态选择对应 {@link MailSenderStrategy}。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
public class MailSenderExecutor {

    private final WebAgentProperties properties;
    private final Map<String, MailSenderStrategy> strategies;

    public MailSenderExecutor(WebAgentProperties properties, List<MailSenderStrategy> strategyList) {
        this.properties = properties;
        Map<String, MailSenderStrategy> map = new LinkedHashMap<>();
        if (strategyList != null) {
            for (MailSenderStrategy strategy : strategyList) {
                if (strategy != null && strategy.provider() != null) {
                    map.put(strategy.provider().trim().toLowerCase(Locale.ROOT), strategy);
                }
            }
        }
        this.strategies = Map.copyOf(map);
    }

    /**
     * 按当前配置路由发送邮件。
     *
     * @param message 待发送邮件消息
     */
    public void send(MailMessage message) {
        MailSenderStrategy strategy = resolveStrategy();
        strategy.send(message);
    }

    /**
     * 解析当前生效的发信策略实现。
     *
     * @return 命中的策略实现
     */
    public MailSenderStrategy resolveStrategy() {
        String configured = properties != null && properties.getMail() != null
                ? properties.getMail().getProvider()
                : null;
        String provider = (configured == null || configured.isBlank())
                ? ConsoleMailSenderStrategy.PROVIDER
                : configured.trim().toLowerCase(Locale.ROOT);
        MailSenderStrategy strategy = strategies.get(provider);
        if (strategy == null) {
            throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "不支持的邮件发信渠道：" + provider);
        }
        return strategy;
    }
}
