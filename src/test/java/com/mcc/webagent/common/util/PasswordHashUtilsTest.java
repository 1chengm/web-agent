package com.mcc.webagent.common.util;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link PasswordHashUtils}（PBKDF2-HMAC-SHA256）与 {@link ClientIpUtils} 单元测试。
 *
 * @author web-agent
 * @since 2026-12-04
 */
class PasswordHashUtilsTest {

    @Test
    void hashesWithRandomSaltAndVerifiesConstantTime() {
        String hash1 = PasswordHashUtils.hash("Secret!2026");
        String hash2 = PasswordHashUtils.hash("Secret!2026");

        assertThat(hash1).startsWith("$pbkdf2-sha256$120000$");
        assertThat(hash2).startsWith("$pbkdf2-sha256$120000$");
        assertThat(hash1).isNotEqualTo(hash2);

        assertThat(PasswordHashUtils.verify("Secret!2026", hash1)).isTrue();
        assertThat(PasswordHashUtils.verify("Secret!2026", hash2)).isTrue();
        assertThat(PasswordHashUtils.verify("WrongPass123", hash1)).isFalse();
    }

    @Test
    void rejectsMalformedOrEmptyHashesAndInputs() {
        assertThatThrownBy(() -> PasswordHashUtils.hash(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PasswordHashUtils.hash("")).isInstanceOf(IllegalArgumentException.class);

        assertThat(PasswordHashUtils.verify(null, "$pbkdf2-sha256$120000$aa$bb")).isFalse();
        assertThat(PasswordHashUtils.verify("pass", null)).isFalse();
        assertThat(PasswordHashUtils.verify("pass", "")).isFalse();
        assertThat(PasswordHashUtils.verify("pass", "e10adc3949ba59abbe56e057f20f883e")).isFalse();
        assertThat(PasswordHashUtils.verify("pass", "$bcrypt$10$abc$def")).isFalse();
        assertThat(PasswordHashUtils.verify("pass", "$pbkdf2-sha256$notanumber$aa$bb")).isFalse();
        assertThat(PasswordHashUtils.verify("pass", "$pbkdf2-sha256$10$aa$bb")).isFalse();
        assertThat(PasswordHashUtils.verify("pass", "$pbkdf2-sha256$120000$!!!$!!!")).isFalse();
    }

    @Test
    void clientIpUtilsExtractsForwardedFromTrustedProxyAndIgnoresSpoofingOnPublicRemote() {
        MockHttpServletRequest behindNginx = new MockHttpServletRequest();
        behindNginx.setRemoteAddr("127.0.0.1");
        behindNginx.addHeader("X-Forwarded-For", "203.0.113.45, 10.0.0.1");
        assertThat(ClientIpUtils.extractClientIp(behindNginx)).isEqualTo("203.0.113.45");

        MockHttpServletRequest realIpReq = new MockHttpServletRequest();
        realIpReq.setRemoteAddr("172.17.0.2");
        realIpReq.addHeader("X-Real-IP", "198.51.100.7");
        assertThat(ClientIpUtils.extractClientIp(realIpReq)).isEqualTo("198.51.100.7");

        // 公网直连忽略客户端伪造的 X-Forwarded-For
        MockHttpServletRequest directPublic = new MockHttpServletRequest();
        directPublic.setRemoteAddr("8.8.8.8");
        directPublic.addHeader("X-Forwarded-For", "1.2.3.4");
        assertThat(ClientIpUtils.extractClientIp(directPublic)).isEqualTo("8.8.8.8");

        // 非 IP/非十六进制字符清洗为安全 Redis 键片段（仅保留 [0-9a-fA-F.:]）
        MockHttpServletRequest dirty = new MockHttpServletRequest();
        dirty.setRemoteAddr("127.0.0.1");
        dirty.addHeader("X-Real-IP", "1.2.3.4;drop table");
        assertThat(ClientIpUtils.extractClientIp(dirty))
                .isEqualTo("1.2.3.4_d_____ab_e")
                .matches("^[0-9a-fA-F.:_]+$");
        assertThat(ClientIpUtils.extractClientIp(null)).isEqualTo("unknown");
    }
}
