package com.mcc.webagent.common.util;

import com.mcc.webagent.common.enums.ModelProtocolEnum;
import com.mcc.webagent.config.WebAgentProperties;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AesGcmCryptoUtils} 与 {@link PublicUrlGuardUtils} 安全加解密、脱敏、SSRF 防护与 URL 归一化单元测试。
 */
class AesGcmAndPublicUrlGuardTest {

    @Test
    void encryptDecryptUsesRandomIvAndDetectsTampering() {
        WebAgentProperties props = new WebAgentProperties();
        props.getSecurity().setCryptoSecret("unit-test-strong-crypto-secret-32-bytes-minimum");
        AesGcmCryptoUtils crypto = new AesGcmCryptoUtils(props);

        AesGcmCryptoUtils.EncryptedPayload p1 = crypto.encrypt("sk-1234567890abcdef");
        AesGcmCryptoUtils.EncryptedPayload p2 = crypto.encrypt("sk-1234567890abcdef");

        assertThat(p1.iv()).isNotEqualTo(p2.iv());
        assertThat(p1.ciphertext()).isNotEqualTo(p2.ciphertext());
        assertThat(crypto.decrypt(p1.ciphertext(), p1.iv())).isEqualTo("sk-1234567890abcdef");

        // 篡改密文末字符应触发 GCM Tag 鉴权失败
        String tampered = p1.ciphertext().substring(0, p1.ciphertext().length() - 2) + "AA";
        assertThatThrownBy(() -> crypto.decrypt(tampered, p1.iv()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void maskApiKeyNeverExposesMiddleCharacters() {
        assertThat(AesGcmCryptoUtils.maskApiKey("sk-1234567890abcd")).isEqualTo("sk-****abcd");
        assertThat(AesGcmCryptoUtils.maskApiKey("short")).isEqualTo("****");
        assertThat(AesGcmCryptoUtils.maskApiKey("   ")).isEqualTo("****");
    }

    @Test
    void blocksPrivateLoopbackMetadataAndNonHttpsUrls() throws Exception {
        assertThatThrownBy(() -> PublicUrlGuardUtils.validatePublicHttpsUri("http://api.openai.com/v1", "API"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("https");
        assertThatThrownBy(() -> PublicUrlGuardUtils.validatePublicHttpsUri("https://localhost:8080/v1", "API"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PublicUrlGuardUtils.validatePublicHttpsUri("https://127.0.0.1/v1", "API"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PublicUrlGuardUtils.validatePublicHttpsUri("https://169.254.169.254/latest", "API"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PublicUrlGuardUtils.validatePublicHttpsUri("https://10.0.0.1/v1", "API"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PublicUrlGuardUtils.validatePublicHttpsUri("https://100.64.0.1/v1", "API"))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(PublicUrlGuardUtils.isBlockedAddress(InetAddress.getByName("192.168.1.1"))).isTrue();
        assertThat(PublicUrlGuardUtils.isBlockedAddress(InetAddress.getByName("169.254.169.254"))).isTrue();
        assertThat(PublicUrlGuardUtils.isBlockedAddress(InetAddress.getByName("100.100.100.200"))).isTrue();
        assertThat(PublicUrlGuardUtils.isBlockedAddress(InetAddress.getByName("fc00::1"))).isTrue();
        assertThat(PublicUrlGuardUtils.isBlockedAddress(InetAddress.getByName("8.8.8.8"))).isFalse();
    }

    @Test
    void normalizesTrailingEndpointPaths() {
        assertThat(PublicUrlGuardUtils.normalizeProviderBaseUrl(
                ModelProtocolEnum.OPENAI_COMPAT, "https://api.deepseek.com/v1/chat/completions/"))
                .isEqualTo("https://api.deepseek.com/v1");
        assertThat(PublicUrlGuardUtils.normalizeProviderBaseUrl(
                ModelProtocolEnum.ANTHROPIC, "https://api.anthropic.com/v1/messages/"))
                .isEqualTo("https://api.anthropic.com");
    }
}
