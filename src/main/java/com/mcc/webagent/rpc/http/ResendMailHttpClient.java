package com.mcc.webagent.rpc.http;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.model.param.ResendMailParam;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resend 邮件 HTTP API 外部防腐层客户端（ACL）。
 * 集中封装 Resend 请求载荷拼装、Bearer 鉴权与异常转化。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
@RequiredArgsConstructor
public class ResendMailHttpClient {

    private static final Logger logger = LoggerFactory.getLogger(ResendMailHttpClient.class);

    @Qualifier("externalRestClient")
    private final RestClient restClient;

    /**
     * 调用 Resend {@code POST /emails} 接口发送单封邮件。
     */
    public void sendEmail(ResendMailParam param) {
        Map<String, Object> payload = new LinkedHashMap<>(6);
        payload.put("from", param.getFrom());
        payload.put("to", List.of(param.getTo()));
        payload.put("subject", param.getSubject());
        if (StringUtils.hasText(param.getHtmlBody())) {
            payload.put("html", param.getHtmlBody());
        }
        if (StringUtils.hasText(param.getTextBody())) {
            payload.put("text", param.getTextBody());
        }

        try {
            ResponseEntity<String> response = restClient.post()
                    .uri(param.getEndpoint())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + param.getApiKey())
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
            logger.error("调用 Resend 发信 API 失败，to={}, error={}", param.getTo(), e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "Resend 邮件发送失败，请稍后重试", e);
        }
    }
}
