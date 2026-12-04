package com.mcc.webagent.strategy.mail;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resend HTTP API 邮件发信策略（{@code provider = "resend"}）：
 * 复用 Spring Boot 4 {@link RestClient} 直调 {@code POST https://api.resend.com/emails}。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
public class ResendMailSenderStrategy implements MailSenderStrategy {

    public static final String PROVIDER = "resend";

    private static final Logger logger = LoggerFactory.getLogger(ResendMailSenderStrategy.class);
    private static final String DEFAULT_ENDPOINT = "https://api.resend.com/emails";

    private final WebAgentProperties properties;
    private final RestClient restClient;

    @Autowired
    public ResendMailSenderStrategy(WebAgentProperties properties) {
        this(properties, RestClient.create());
    }

    ResendMailSenderStrategy(WebAgentProperties properties, RestClient restClient) {
        this.properties = properties;
        this.restClient = restClient;
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public void send(MailMessage message) {
        WebAgentProperties.Mail mailProps = properties.getMail();
        WebAgentProperties.Mail.Resend resend = mailProps.getResend();
        if (resend == null || resend.getApiKey() == null || resend.getApiKey().isBlank()) {
            throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "Resend API Key 未配置");
        }
        String endpoint = (resend.getEndpoint() != null && !resend.getEndpoint().isBlank())
                ? resend.getEndpoint().trim()
                : DEFAULT_ENDPOINT;
        String fromAddress = mailProps.getFromAddress() != null ? mailProps.getFromAddress().trim() : "";
        if (fromAddress.isBlank()) {
            throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "发件人邮箱地址未配置");
        }
        String from = (mailProps.getFromName() != null && !mailProps.getFromName().isBlank())
                ? mailProps.getFromName().trim() + " <" + fromAddress + ">"
                : fromAddress;

        Map<String, Object> payload = new LinkedHashMap<>(6);
        payload.put("from", from);
        payload.put("to", List.of(message.to()));
        payload.put("subject", message.subject());
        if (message.htmlBody() != null && !message.htmlBody().isBlank()) {
            payload.put("html", message.htmlBody());
        }
        if (message.textBody() != null && !message.textBody().isBlank()) {
            payload.put("text", message.textBody());
        }

        try {
            ResponseEntity<String> response = restClient.post()
                    .uri(endpoint)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + resend.getApiKey().trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toEntity(String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                logger.error("Resend 返回非 2xx 响应，status={}, body={}",
                        response.getStatusCode().value(), response.getBody());
                throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "Resend 邮件发送失败");
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            logger.error("调用 Resend 发信 API 失败，to={}, error={}", message.to(), e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "Resend 邮件发送失败，请稍后重试", e);
        }
    }
}
