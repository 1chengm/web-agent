package com.mcc.webagent.controller;

import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArtifactDownloadSignUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.service.ArtifactService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayInputStream;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ArtifactController#publicSignedDownload} 无状态 HMAC 验签下载端点单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class ArtifactControllerTest {

    private ArtifactService artifactService;
    private WebAgentProperties properties;
    private JwtUtils jwtUtils;
    private ArtifactController controller;

    @BeforeEach
    void setUp() {
        artifactService = Mockito.mock(ArtifactService.class);
        properties = new WebAgentProperties();
        properties.getJwt().setSecret("jwt-secret-for-artifact-controller-test-32bytes!");
        jwtUtils = new JwtUtils(properties);
        jwtUtils.init();
        controller = new ArtifactController(artifactService, properties, jwtUtils);
    }

    @Test
    void publicSignedDownloadVerifiesHmacAndStreamsDbFilename() throws Exception {
        long exp = Instant.now().getEpochSecond() + 3600L;
        String effectiveSecret = ArtifactDownloadSignUtils.resolveEffectiveSecret(
                properties.getChannel().getDownloadSignSecret(),
                jwtUtils.getEffectiveSecretRaw());
        String sig = ArtifactDownloadSignUtils.sign(42L, exp, effectiveSecret);

        byte[] payload = new byte[]{0x50, 0x4B, 0x03, 0x04};
        when(artifactService.openPublicSignedDownload(42L)).thenReturn(new ArtifactDownloadDTO(
                42L,
                "年度复盘.pptx",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                (long) payload.length,
                new ByteArrayInputStream(payload)));

        ResponseEntity<Resource> response = controller.publicPathSignedDownload(42L, exp, sig, "deck-42.pptx");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getFirst(HttpHeaderConstant.X_CONTENT_TYPE_OPTIONS))
                .isEqualTo(HttpHeaderConstant.X_CONTENT_TYPE_OPTIONS_NOSNIFF);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .contains("attachment")
                .contains("UTF-8''");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getContentAsByteArray()).isEqualTo(payload);

        // 兼容历史查询参数签名格式
        when(artifactService.openPublicSignedDownload(42L)).thenReturn(new ArtifactDownloadDTO(
                42L,
                "年度复盘.pptx",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                (long) payload.length,
                new ByteArrayInputStream(payload)));
        ResponseEntity<Resource> legacyResp = controller.publicSignedDownload(42L, "deck-42.pptx", exp, sig);
        assertThat(legacyResp.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void publicSignedDownloadRejectsInvalidOrExpiredSignatureWithoutTouchingService() {
        long past = Instant.now().getEpochSecond() - 10L;
        String effectiveSecret = ArtifactDownloadSignUtils.resolveEffectiveSecret(
                properties.getChannel().getDownloadSignSecret(),
                jwtUtils.getEffectiveSecretRaw());
        String expiredSig = ArtifactDownloadSignUtils.sign(42L, past, effectiveSecret);

        assertThatThrownBy(() -> controller.publicSignedDownload(42L, "deck-42.pptx", past, expiredSig))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.ARTIFACT_DOWNLOAD_SIGN_INVALID);

        long future = Instant.now().getEpochSecond() + 3600L;
        assertThatThrownBy(() -> controller.publicSignedDownload(42L, "deck-42.pptx", future, "tampered-sig"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.ARTIFACT_DOWNLOAD_SIGN_INVALID);

        assertThatThrownBy(() -> controller.publicSignedDownload(42L, "deck-42.pptx", null, null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.ARTIFACT_DOWNLOAD_SIGN_INVALID);

        verify(artifactService, never()).openPublicSignedDownload(anyLong());
    }
}
