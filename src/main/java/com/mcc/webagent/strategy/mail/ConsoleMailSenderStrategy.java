package com.mcc.webagent.strategy.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 本地开发兜底控制台发信策略（{@code provider = "console"}）：
 * 不触发真实外发网络请求，直接在服务端日志清晰打印收件人、用途和 6 位验证码。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
public class ConsoleMailSenderStrategy implements MailSenderStrategy {

    public static final String PROVIDER = "console";

    private static final Logger logger = LoggerFactory.getLogger(ConsoleMailSenderStrategy.class);

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public void send(MailMessage message) {
        if (message == null) {
            return;
        }
        logger.info("[MAIL-CONSOLE] to={} | purpose={} | subject={} | code={}",
                message.to(),
                message.purpose() != null ? message.purpose().name() : "-",
                message.subject(),
                message.code() != null ? message.code() : "-");
    }
}
