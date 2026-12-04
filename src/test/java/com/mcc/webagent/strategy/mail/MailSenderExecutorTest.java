package com.mcc.webagent.strategy.mail;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.MailPurposeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.MailMessageDTO;
import com.mcc.webagent.rpc.http.ResendMailHttpClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * {@link MailSenderExecutor} 与 {@code console} / {@code smtp} / {@code resend} 策略单元测试。
 *
 * @author web-agent
 * @since 2026-12-04
 */
class MailSenderExecutorTest {

    private static final MailMessageDTO SAMPLE_MSG = new MailMessageDTO(
            "alice@example.com",
            "[Epsilon] 注册账号验证码：123456",
            "您的验证码为 123456",
            "<p>123456</p>",
            MailPurposeEnum.REGISTER,
            "123456");

    @Test
    void executorRoutesConsoleDefaultAndRejectsUnknownProvider() {
        WebAgentProperties props = new WebAgentProperties();
        props.getMail().setProvider("console");
        ConsoleMailSenderStrategy console = new ConsoleMailSenderStrategy();
        SmtpMailSenderStrategy smtp = new SmtpMailSenderStrategy(props);
        ResendMailSenderStrategy resend = new ResendMailSenderStrategy(props, new ResendMailHttpClient(RestClient.create()));

        MailSenderExecutor executor = new MailSenderExecutor(props, List.of(console, smtp, resend));
        assertThat(executor.resolveStrategy()).isSameAs(console);
        executor.send(SAMPLE_MSG);

        props.getMail().setProvider("");
        assertThat(executor.resolveStrategy()).isSameAs(console);

        props.getMail().setProvider("unknown-provider");
        assertThatThrownBy(() -> executor.send(SAMPLE_MSG))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.MAIL_SEND_FAILED);
    }

    @Test
    void smtpStrategyBuildsAliyunDirectMail465SslSenderAndValidatesHost() {
        WebAgentProperties props = new WebAgentProperties();
        props.getMail().setProvider("smtp");
        props.getMail().getSmtp().setHost("smtpdm.aliyun.com");
        props.getMail().getSmtp().setPort(465);
        props.getMail().getSmtp().setUsername("no-reply@epsilon.beauty");
        props.getMail().getSmtp().setPassword("smtp-secret");
        props.getMail().getSmtp().setSslEnabled(true);
        props.getMail().getSmtp().setStarttlsEnabled(false);

        SmtpMailSenderStrategy smtp = new SmtpMailSenderStrategy(props);
        JavaMailSenderImpl sender = smtp.buildMailSender(props.getMail().getSmtp());

        assertThat(sender.getHost()).isEqualTo("smtpdm.aliyun.com");
        assertThat(sender.getPort()).isEqualTo(465);
        assertThat(sender.getUsername()).isEqualTo("no-reply@epsilon.beauty");
        assertThat(sender.getPassword()).isEqualTo("smtp-secret");
        assertThat(sender.getJavaMailProperties().getProperty("mail.smtp.ssl.enable")).isEqualTo("true");
        assertThat(sender.getJavaMailProperties().getProperty("mail.smtp.ssl.trust")).isEqualTo("smtpdm.aliyun.com");
        assertThat(sender.getJavaMailProperties().getProperty("mail.smtp.auth")).isEqualTo("true");

        props.getMail().getSmtp().setHost("");
        assertThatThrownBy(() -> smtp.send(SAMPLE_MSG))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.MAIL_SEND_FAILED);
    }

    @Test
    void resendStrategyPostsJsonWithBearerTokenAndHandlesErrors() {
        WebAgentProperties props = new WebAgentProperties();
        props.getMail().setProvider("resend");
        props.getMail().setFromAddress("no-reply@epsilon.beauty");
        props.getMail().setFromName("Epsilon");
        props.getMail().getResend().setApiKey("re_test_key_123");
        props.getMail().getResend().setEndpoint("https://api.resend.com/emails");

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ResendMailSenderStrategy resend = new ResendMailSenderStrategy(props, new ResendMailHttpClient(builder.build()));

        server.expect(requestTo("https://api.resend.com/emails"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer re_test_key_123"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.from").value("Epsilon <no-reply@epsilon.beauty>"))
                .andExpect(jsonPath("$.to[0]").value("alice@example.com"))
                .andExpect(jsonPath("$.subject").value(SAMPLE_MSG.getSubject()))
                .andRespond(withSuccess("{\"id\":\"mail_1\"}", MediaType.APPLICATION_JSON));

        resend.send(SAMPLE_MSG);
        server.verify();

        // 非 2xx 返回 MAIL_SEND_FAILED
        server.reset();
        server.expect(requestTo("https://api.resend.com/emails"))
                .andRespond(withBadRequest().body("{\"message\":\"invalid\"}"));
        assertThatThrownBy(() -> resend.send(SAMPLE_MSG))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.MAIL_SEND_FAILED);

        // 缺少 API Key 拒绝发送
        props.getMail().getResend().setApiKey("");
        assertThatThrownBy(() -> resend.send(SAMPLE_MSG))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.MAIL_SEND_FAILED);
    }
}
