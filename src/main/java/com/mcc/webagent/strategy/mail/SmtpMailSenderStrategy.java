package com.mcc.webagent.strategy.mail;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.MailMessageDTO;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * 标准 SMTP 邮件发信策略（{@code provider = "smtp"}）：
 * 直接基于 {@code webagent.mail.smtp.*} 自建 {@link JavaMailSenderImpl}，
 * 兼容阿里云邮件推送 DirectMail 465 SSL 与 STARTTLS 邮局，不依赖 {@code spring.mail.*} 自动装配。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
@RequiredArgsConstructor
public class SmtpMailSenderStrategy implements MailSenderStrategy {

    public static final String PROVIDER = "smtp";

    private static final Logger logger = LoggerFactory.getLogger(SmtpMailSenderStrategy.class);

    private final WebAgentProperties properties;

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public void send(MailMessageDTO message) {
        WebAgentProperties.Mail mailProps = properties.getMail();
        WebAgentProperties.Mail.Smtp smtp = mailProps.getSmtp();
        JavaMailSenderImpl sender = buildMailSender(smtp);

        String fromAddress = resolveFromAddress(mailProps, smtp);
        String fromName = mailProps.getFromName();
        try {
            MimeMessage mimeMessage = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, StandardCharsets.UTF_8.name());
            if (StringUtils.hasText(fromName)) {
                helper.setFrom(new InternetAddress(fromAddress, fromName.trim(), StandardCharsets.UTF_8.name()));
            } else {
                helper.setFrom(fromAddress);
            }
            helper.setTo(message.getTo());
            helper.setSubject(message.getSubject());
            String text = message.getTextBody() != null ? message.getTextBody() : "";
            String html = message.getHtmlBody() != null ? message.getHtmlBody() : text;
            helper.setText(text, html);
            sender.send(mimeMessage);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            logger.error("SMTP 发送邮件失败，to={}, host={}, port={}, error={}",
                    message.getTo(), smtp.getHost(), smtp.getPort(), e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "SMTP 邮件发送失败，请稍后重试", e);
        }
    }

    JavaMailSenderImpl buildMailSender(WebAgentProperties.Mail.Smtp smtp) {
        if (smtp == null || !StringUtils.hasText(smtp.getHost())) {
            throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "SMTP 服务器地址未配置");
        }
        String host = smtp.getHost().trim();
        int port = smtp.getPort() > 0 ? smtp.getPort() : (smtp.isSslEnabled() ? 465 : 587);

        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(port);
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
        boolean hasAuth = StringUtils.hasText(smtp.getUsername());
        if (hasAuth) {
            sender.setUsername(smtp.getUsername().trim());
            sender.setPassword(smtp.getPassword() != null ? smtp.getPassword() : "");
        }

        Properties javaMailProps = new Properties();
        javaMailProps.setProperty("mail.transport.protocol", "smtp");
        javaMailProps.setProperty("mail.smtp.auth", String.valueOf(hasAuth));
        javaMailProps.setProperty("mail.smtp.ssl.enable", String.valueOf(smtp.isSslEnabled()));
        javaMailProps.setProperty("mail.smtp.starttls.enable", String.valueOf(smtp.isStarttlsEnabled()));
        javaMailProps.setProperty("mail.smtp.starttls.required", String.valueOf(smtp.isStarttlsEnabled()));
        if (smtp.isSslEnabled()) {
            javaMailProps.setProperty("mail.smtp.ssl.trust", host);
        }
        int connectTimeout = Math.max(1000, smtp.getConnectTimeoutMs());
        int readTimeout = Math.max(1000, smtp.getReadTimeoutMs());
        javaMailProps.setProperty("mail.smtp.connectiontimeout", String.valueOf(connectTimeout));
        javaMailProps.setProperty("mail.smtp.timeout", String.valueOf(readTimeout));
        javaMailProps.setProperty("mail.smtp.writetimeout", String.valueOf(readTimeout));
        sender.setJavaMailProperties(javaMailProps);
        return sender;
    }

    private static String resolveFromAddress(
            WebAgentProperties.Mail mailProps,
            WebAgentProperties.Mail.Smtp smtp) {
        if (StringUtils.hasText(mailProps.getFromAddress())) {
            return mailProps.getFromAddress().trim();
        }
        if (StringUtils.hasText(smtp.getUsername())) {
            return smtp.getUsername().trim();
        }
        throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "发件人邮箱地址未配置");
    }
}
