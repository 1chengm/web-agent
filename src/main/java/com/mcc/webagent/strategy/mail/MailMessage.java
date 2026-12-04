package com.mcc.webagent.strategy.mail;

import com.mcc.webagent.common.enums.MailPurposeEnum;

/**
 * 待发送邮件消息值对象。
 *
 * @param to       收件人邮箱
 * @param subject  邮件主题
 * @param textBody 纯文本正文
 * @param htmlBody HTML 正文
 * @param purpose  验证码用途（非验证码邮件可为空）
 * @param code     原始 6 位验证码（仅用于 {@code console} 开发兜底日志清晰输出）
 * @author web-agent
 * @since 2026-12-04
 */
public record MailMessage(
        String to,
        String subject,
        String textBody,
        String htmlBody,
        MailPurposeEnum purpose,
        String code) {
}
