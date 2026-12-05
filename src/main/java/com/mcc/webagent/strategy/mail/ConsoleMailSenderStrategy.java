package com.mcc.webagent.strategy.mail;

import lombok.extern.slf4j.Slf4j;
import com.mcc.webagent.model.dto.MailMessageDTO;
import org.springframework.stereotype.Component;

/**
 * 本地开发兜底控制台发信策略（{@code provider = "console"}）：
 * 不触发真实外发网络请求，直接在服务端日志清晰打印收件人、用途和 6 位验证码。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
@Slf4j
public class ConsoleMailSenderStrategy implements MailSenderStrategy {

    public static final String PROVIDER = "console";


    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public void send(MailMessageDTO message) {
        if (message == null) {
            return;
        }
        log.info("[MAIL-CONSOLE] to={} | purpose={} | subject={} | code={}",
                message.getTo(),
                message.getPurpose() != null ? message.getPurpose().name() : "-",
                message.getSubject(),
                message.getCode() != null ? message.getCode() : "-");
    }
}
