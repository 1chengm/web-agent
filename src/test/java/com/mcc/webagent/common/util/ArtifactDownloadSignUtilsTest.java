package com.mcc.webagent.common.util;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ArtifactDownloadSignUtils} 无状态 HMAC-SHA256 签名、常量时间验签与域分离密钥派生单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class ArtifactDownloadSignUtilsTest {

    private static final String SECRET = "test-secret-key-for-hmac-signing-32bytes!";

    @Test
    void shouldSignVerifyAndRejectTamperedOrExpiredDownloadLinks() {
        long now = Instant.now().getEpochSecond();
        long exp = now + 3600;
        String sig = ArtifactDownloadSignUtils.sign(42L, exp, SECRET);

        assertTrue(ArtifactDownloadSignUtils.verify(42L, exp, sig, SECRET, now));
        assertFalse(ArtifactDownloadSignUtils.verify(43L, exp, sig, SECRET, now));
        assertFalse(ArtifactDownloadSignUtils.verify(42L, exp + 1, sig, SECRET, now));
        assertFalse(ArtifactDownloadSignUtils.verify(42L, exp, sig + "x", SECRET, now));
        assertFalse(ArtifactDownloadSignUtils.verify(42L, now,
                ArtifactDownloadSignUtils.sign(42L, now, SECRET), SECRET, now));
        assertFalse(ArtifactDownloadSignUtils.verify(42L, now - 1,
                ArtifactDownloadSignUtils.sign(42L, now - 1, SECRET), SECRET, now));
    }

    @Test
    void shouldDeriveDomainSeparatedSecretSafelyWhenCustomSecretBlank() {
        String derived1 = ArtifactDownloadSignUtils.resolveEffectiveSecret("", "base-jwt-secret");
        String derived2 = ArtifactDownloadSignUtils.resolveEffectiveSecret("   ", "base-jwt-secret");
        String derivedOther = ArtifactDownloadSignUtils.resolveEffectiveSecret("", "other-jwt-secret");

        assertNotNull(derived1);
        assertFalse(derived1.isBlank());
        assertNotEquals("base-jwt-secret", derived1);
        assertEquals(derived1, derived2);
        assertNotEquals(derived1, derivedOther);

        assertEquals("explicit-secret",
                ArtifactDownloadSignUtils.resolveEffectiveSecret(" explicit-secret ", "base-jwt-secret"));
    }

    @Test
    void shouldBuildVerifiablePublicDownloadUrlWithPptxPathSuffix() {
        String url = ArtifactDownloadSignUtils.buildPublicDownloadUrl(
                "https://www.epsilon.beauty/", 42L, "deck-42.pptx", 3600L, SECRET);
        assertTrue(url.startsWith("https://www.epsilon.beauty/api/artifacts/42/public-download/deck-42.pptx?exp="));
        assertTrue(url.contains("&sig="));

        String query = url.substring(url.indexOf('?') + 1);
        String[] parts = query.split("&");
        long exp = Long.parseLong(parts[0].substring("exp=".length()));
        String sig = parts[1].substring("sig=".length());
        assertTrue(ArtifactDownloadSignUtils.verify(42L, exp, sig, SECRET));
    }
}
