package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.DistValidationDTO;
import com.mcc.webagent.model.dto.StagePreviewDTO;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link PublishServiceImpl} 内聚静态产物安全与路径校验单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class PublishServiceImplTest {

    private final PublishServiceImpl publishService;

    PublishServiceImplTest() {
        WebAgentProperties props = new WebAgentProperties();
        this.publishService = new PublishServiceImpl(props, null, null, null, null, null, null);
    }

    @Test
    void acceptsValidRelativeVueDist() throws Exception {
        Map<String, String> files = new LinkedHashMap<>(4);
        files.put("index.html",
                "<!doctype html><html><head><script type=\"module\" src=\"./assets/index-123.js\"></script></head>"
                        + "<body><div id=\"app\"></div></body></html>");
        files.put("assets/index-123.js", "console.log('hello coffee shop');");

        DistValidationDTO result = publishService.validateDistArchive(createTarGz(files));
        assertThat(result.isValid()).isTrue();
        assertThat(result.getFileCount()).isEqualTo(2);
        assertThat(result.getContentHash()).hasSize(64);
        assertThat(result.getErrors()).isEmpty();
    }

    @Test
    void rejectsAbsoluteAssetsExternalCdnDotEnvSecretsAndZipSlip() throws Exception {
        DistValidationDTO absAssets = publishService.validateDistArchive(createTarGz(Map.of(
                "index.html", "<script src=\"/assets/index.js\"></script>")));
        assertThat(absAssets.isValid()).isFalse();
        assertThat(absAssets.getErrors()).anyMatch(e -> e.contains("/assets/"));

        DistValidationDTO cdn = publishService.validateDistArchive(createTarGz(Map.of(
                "index.html", "<script src=\"https://cdn.example.com/evil.js\"></script>")));
        assertThat(cdn.isValid()).isFalse();
        assertThat(cdn.getErrors()).anyMatch(e -> e.contains("CDN"));

        DistValidationDTO dotEnv = publishService.validateDistArchive(createTarGz(Map.of(
                "index.html", "<html></html>",
                ".env", "FOO=bar")));
        assertThat(dotEnv.isValid()).isFalse();
        assertThat(dotEnv.getErrors()).anyMatch(e -> e.contains(".env"));

        DistValidationDTO secret = publishService.validateDistArchive(createTarGz(Map.of(
                "index.html", "<html></html>",
                "assets/app.js", "const k = 'sk-test1234567890abcdef';")));
        assertThat(secret.isValid()).isFalse();
        assertThat(secret.getErrors()).anyMatch(e -> e.contains("API Key"));

        DistValidationDTO slip = publishService.validateDistArchive(createTarGz(Map.of(
                "index.html", "<html></html>",
                "../../evil.txt", "pwn")));
        assertThat(slip.isValid()).isFalse();
        assertThat(slip.getErrors()).anyMatch(e -> e.contains("非法路径"));
    }

    @Test
    void stagePreviewThrowsSiteDistInvalidBusinessExceptionOnInvalidArchive() throws Exception {
        byte[] badArchive = createTarGz(Map.of(
                "index.html", "<script src=\"/assets/index.js\"></script>"));

        StagePreviewDTO previewDTO = StagePreviewDTO.builder()
                .userId(1L)
                .siteId(2L)
                .conversationId(3L)
                .turnId(4L)
                .title("demo")
                .distTarGz(badArchive)
                .srcTarGz(new byte[0])
                .build();

        assertThatThrownBy(() -> publishService.stagePreview(previewDTO))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getErrorCode()).isEqualTo(ErrorCodeEnum.SITE_DIST_INVALID);
                    assertThat(be.getDetails()).anyMatch(e -> e.contains("/assets/"));
                });
    }

    private static byte[] createTarGz(Map<String, String> entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream gzos = new GzipCompressorOutputStream(baos);
             TarArchiveOutputStream taos = new TarArchiveOutputStream(gzos)) {
            taos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (Map.Entry<String, String> e : entries.entrySet()) {
                byte[] bytes = e.getValue().getBytes(StandardCharsets.UTF_8);
                TarArchiveEntry entry = new TarArchiveEntry(e.getKey());
                entry.setSize(bytes.length);
                taos.putArchiveEntry(entry);
                taos.write(bytes);
                taos.closeArchiveEntry();
            }
        }
        return baos.toByteArray();
    }
}
