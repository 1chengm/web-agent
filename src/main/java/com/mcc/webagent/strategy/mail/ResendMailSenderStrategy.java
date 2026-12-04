package com.mcc.webagent.strategy.mail;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.MailMessageDTO;
import com.mcc.webagent.model.param.ResendMailParam;
import com.mcc.webagent.rpc.http.ResendMailHttpClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Resend HTTP API 邮件发信策略（{@code provider = "resend"}）。
 * 负责发信配置校验与参数拷贝，HTTP 协议调用全部委托给 {@link ResendMailHttpClient}。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
@RequiredArgsConstructor
public class ResendMailSenderStrategy implements MailSenderStrategy {

    public static final String PROVIDER = "resend";
    private static final String DEFAULT_ENDPOINT = "https://api.resend.com/emails";

    private final WebAgentProperties properties;
    private final ResendMailHttpClient resendMailHttpClient;

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public void send(MailMessageDTO message) {
        WebAgentProperties.Mail mailProps = properties.getMail();
        WebAgentProperties.Mail.Resend resend = mailProps.getResend();
        if (resend == null || !StringUtils.hasText(resend.getApiKey())) {
            throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "Resend API Key 未配置");
        }
        if (!StringUtils.hasText(mailProps.getFromAddress())) {
            throw BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED, "发件人邮箱地址未配置");
        }
        String fromAddress = mailProps.getFromAddress().trim();
        String from = StringUtils.hasText(mailProps.getFromName())
                ? mailProps.getFromName().trim() + " <" + fromAddress + ">"
                : fromAddress;

        ResendMailParam param = BeanCopyUtils.copy(message, ResendMailParam::new);
        param.setEndpoint(StringUtils.hasText(resend.getEndpoint()) ? resend.getEndpoint().trim() : DEFAULT_ENDPOINT);
        param.setApiKey(resend.getApiKey().trim());
        param.setFrom(from);
        resendMailHttpClient.sendEmail(param);
    }
}
