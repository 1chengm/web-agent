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
    void shouldBuildVerifiablePublicDownloadUrlWithZeroQueryAndPptxPathSuffix() {
        String url = ArtifactDownloadSignUtils.buildPublicDownloadUrl(
                "https://www.epsilon.beauty/", 42L, "deck-42.pptx", 3600L, SECRET);
        assertTrue(url.startsWith("https://www.epsilon.beauty/api/artifacts/42/public-download/"));
        assertTrue(url.endsWith("/deck-42.pptx"));
        assertFalse(url.contains("?"), "零 Query String 避免 QQ 富媒体抓取器将 ?exp=... 拼进展示文件名");

        String tail = url.substring("https://www.epsilon.beauty/api/artifacts/42/public-download/".length());
        String[] segments = tail.split("/");
        assertEquals(3, segments.length);
        long exp = Long.parseLong(segments[0]);
        String sig = segments[1];
        assertEquals("deck-42.pptx", segments[2]);
        assertTrue(ArtifactDownloadSignUtils.verify(42L, exp, sig, SECRET));

        // 含中文标题时自动收敛为短 ASCII 路径段 ppt-{id}.pptx，避免 %E4%B8%89... 乱码与链接过长
        String cnUrl = ArtifactDownloadSignUtils.buildPublicDownloadUrl(
                "https://www.epsilon.beauty/", 20L, "三角函数与解三角形专题.pptx", 3600L, SECRET);
        assertTrue(cnUrl.endsWith("/ppt-20.pptx"));
        assertFalse(cnUrl.contains("%"));
    }
}
