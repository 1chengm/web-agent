package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.MailPurposeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.MailMessageDTO;
import com.mcc.webagent.model.param.EmailCodeSendParam;
import com.mcc.webagent.model.param.EmailCodeVerifyParam;
import com.mcc.webagent.model.vo.EmailCodeSendVO;
import com.mcc.webagent.strategy.mail.MailSenderExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link EmailVerificationServiceImpl} 冷却、日限额、失败回滚、Lua 原子校验与场景隔离单元测试。
 *
 * @author web-agent
 * @since 2026-12-04
 */
class EmailVerificationServiceTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private HashOperations<String, Object, Object> hashOps;
    private MailSenderExecutor mailSenderExecutor;
    private EmailVerificationServiceImpl service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        hashOps = mock(HashOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);

        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redisTemplate);

        mailSenderExecutor = mock(MailSenderExecutor.class);
        WebAgentProperties properties = new WebAgentProperties();
        properties.getMail().setCodeTtlSeconds(300);
        properties.getMail().setCooldownSeconds(60);
        properties.getMail().setDailyEmailLimit(20);
        properties.getMail().setDailyIpLimit(60);
        properties.getMail().setMaxVerifyAttempts(5);

        service = new EmailVerificationServiceImpl(provider, mailSenderExecutor, properties);
    }

    @Test
    void sendCodeStoresHashedCodeAcquiresCooldownAndIncrementsDailyCounters() {
        when(valueOps.get(anyString())).thenReturn(null);
        when(valueOps.setIfAbsent(contains("auth:email:cooldown:REGISTER:alice@example.com"), eq("1"), eq(Duration.ofSeconds(60))))
                .thenReturn(true);
        when(valueOps.increment(anyString())).thenReturn(1L);

        EmailCodeSendVO vo = service.sendCode(new EmailCodeSendParam(MailPurposeEnum.REGISTER, "alice@example.com", "203.0.113.10"));

        assertThat(vo.getCooldownSeconds()).isEqualTo(60);
        assertThat(vo.getExpireSeconds()).isEqualTo(300);

        ArgumentCaptor<MailMessageDTO> msgCaptor = ArgumentCaptor.forClass(MailMessageDTO.class);
        verify(mailSenderExecutor).send(msgCaptor.capture());
        MailMessageDTO sent = msgCaptor.getValue();
        assertThat(sent.getTo()).isEqualTo("alice@example.com");
        assertThat(sent.getPurpose()).isEqualTo(MailPurposeEnum.REGISTER);
        assertThat(sent.getCode()).matches("\\d{6}");
        assertThat(sent.getHtmlBody())
                .contains("https://www.epsilon.beauty/epsilon-logo.png")
                .contains("https://www.epsilon.beauty")
                .contains("www.epsilon.beauty")
                .contains("#183153")
                .contains("#0D6E76")
                .contains("#EAB028")
                .contains("#B53E24")
                .contains(sent.getCode());
        assertThat(sent.getTextBody())
                .contains("https://www.epsilon.beauty")
                .contains(sent.getCode());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<Object, Object>> hashCaptor = ArgumentCaptor.forClass(Map.class);
        verify(hashOps).putAll(eq("auth:email:code:REGISTER:alice@example.com"), hashCaptor.capture());
        assertThat(hashCaptor.getValue().get("codeHash"))
                .isEqualTo(EmailVerificationServiceImpl.hashCode(MailPurposeEnum.REGISTER, "alice@example.com", sent.getCode()));
        assertThat(hashCaptor.getValue().get("attempts")).isEqualTo("0");
        verify(redisTemplate).expire("auth:email:code:REGISTER:alice@example.com", Duration.ofSeconds(300));
    }

    @Test
    void sendCodeRejectsDuringCooldownAndDailyLimits() {
        when(valueOps.get(anyString())).thenReturn("1");
        when(valueOps.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(false);

        assertThatThrownBy(() -> service.sendCode(new EmailCodeSendParam(MailPurposeEnum.LOGIN, "alice@example.com", "1.1.1.1")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.EMAIL_CODE_COOLDOWN);
        verify(mailSenderExecutor, never()).send(any());

        when(valueOps.get(contains("auth:email:daily:email:"))).thenReturn("20");
        assertThatThrownBy(() -> service.sendCode(new EmailCodeSendParam(MailPurposeEnum.LOGIN, "alice@example.com", "1.1.1.1")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.EMAIL_CODE_LIMIT_EXCEEDED);

        when(valueOps.get(contains("auth:email:daily:email:"))).thenReturn("5");
        when(valueOps.get(contains("auth:email:daily:ip:"))).thenReturn("60");
        assertThatThrownBy(() -> service.sendCode(new EmailCodeSendParam(MailPurposeEnum.LOGIN, "alice@example.com", "1.1.1.1")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.EMAIL_CODE_LIMIT_EXCEEDED);
    }

    @Test
    void sendCodeRollsBackCodeAndCooldownWhenMailDeliveryFails() {
        when(valueOps.get(anyString())).thenReturn(null);
        when(valueOps.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        doThrow(BusinessException.of(ErrorCodeEnum.MAIL_SEND_FAILED)).when(mailSenderExecutor).send(any());

        assertThatThrownBy(() -> service.sendCode(new EmailCodeSendParam(MailPurposeEnum.REGISTER, "fail@example.com", "2.2.2.2")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.MAIL_SEND_FAILED);

        verify(redisTemplate).delete("auth:email:code:REGISTER:fail@example.com");
        verify(redisTemplate).delete("auth:email:cooldown:REGISTER:fail@example.com");
        verify(valueOps, never()).increment(anyString());
    }

    @SuppressWarnings("unchecked")
    @Test
    void verifyAndConsumeExecutesAtomicLuaScriptAndHandlesAllOutcomes() {
        String expectedHash = EmailVerificationServiceImpl.hashCode(MailPurposeEnum.LOGIN, "bob@example.com", "654321");

        when(redisTemplate.execute(any(RedisScript.class), eq(List.of("auth:email:code:LOGIN:bob@example.com")),
                eq(expectedHash), eq("5"))).thenReturn(1L);
        service.verifyAndConsume(new EmailCodeVerifyParam(MailPurposeEnum.LOGIN, "bob@example.com", "654321"));

        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any())).thenReturn(-1L);
        assertThatThrownBy(() -> service.verifyAndConsume(new EmailCodeVerifyParam(MailPurposeEnum.LOGIN, "bob@example.com", "654321")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.EMAIL_CODE_INVALID);

        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any())).thenReturn(0L);
        assertThatThrownBy(() -> service.verifyAndConsume(new EmailCodeVerifyParam(MailPurposeEnum.LOGIN, "bob@example.com", "111111")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.EMAIL_CODE_INVALID);

        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any())).thenReturn(-2L);
        assertThatThrownBy(() -> service.verifyAndConsume(new EmailCodeVerifyParam(MailPurposeEnum.LOGIN, "bob@example.com", "111111")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.EMAIL_CODE_TOO_MANY_ATTEMPTS);

        assertThatThrownBy(() -> service.verifyAndConsume(new EmailCodeVerifyParam(MailPurposeEnum.LOGIN, "bob@example.com", "12ab")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.EMAIL_CODE_INVALID);

        String registerHash = EmailVerificationServiceImpl.hashCode(MailPurposeEnum.REGISTER, "bob@example.com", "654321");
        assertThat(registerHash).isNotEqualTo(expectedHash);
    }
}
