package com.mcc.webagent.strategy.mail;

import com.mcc.webagent.model.dto.MailMessageDTO;

/**
 * 邮件发信渠道策略接口（支持 {@code console}、{@code smtp}、{@code resend}）。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public interface MailSenderStrategy {

    /**
     * 策略渠道标识（小写，如 {@code console} / {@code smtp} / {@code resend}）。
     */
    String provider();

    /**
     * 发送邮件消息；失败时抛出 {@link com.mcc.webagent.common.exception.BusinessException}。
     *
     * @param message 待发送邮件内容 DTO
     */
    void send(MailMessageDTO message);
}
