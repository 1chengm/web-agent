package com.mcc.webagent.site;

import com.mcc.webagent.config.WebAgentProperties;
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

/**
 * {@link DistValidator} 静态产物安全与路径校验单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class DistValidatorTest {

    private final DistValidator validator;

    DistValidatorTest() {
        WebAgentProperties props = new WebAgentProperties();
        this.validator = new DistValidator(props);
    }

    @Test
    void acceptsValidRelativeVueDist() throws Exception {
        Map<String, String> files = new LinkedHashMap<>(4);
        files.put("index.html",
                "<!doctype html><html><head><script type=\"module\" src=\"./assets/index-123.js\"></script></head>"
                        + "<body><div id=\"app\"></div></body></html>");
        files.put("assets/index-123.js", "console.log('hello coffee shop');");

        DistValidator.ValidationResult result = validator.validate(createTarGz(files));
        assertThat(result.valid()).isTrue();
        assertThat(result.fileCount()).isEqualTo(2);
        assertThat(result.contentHash()).hasSize(64);
        assertThat(result.errors()).isEmpty();
    }

    @Test
    void rejectsAbsoluteAssetsExternalCdnDotEnvSecretsAndZipSlip() throws Exception {
        // 拦截绝对路径 /assets/
        DistValidator.ValidationResult absAssets = validator.validate(createTarGz(Map.of(
                "index.html", "<script src=\"/assets/index.js\"></script>")));
        assertThat(absAssets.valid()).isFalse();
        assertThat(absAssets.errors()).anyMatch(e -> e.contains("/assets/"));

        // 拦截外链 CDN script 标签
        DistValidator.ValidationResult cdn = validator.validate(createTarGz(Map.of(
                "index.html", "<script src=\"https://cdn.example.com/evil.js\"></script>")));
        assertThat(cdn.valid()).isFalse();
        assertThat(cdn.errors()).anyMatch(e -> e.contains("CDN"));

        // 拦截 .env 敏感文件
        DistValidator.ValidationResult dotEnv = validator.validate(createTarGz(Map.of(
                "index.html", "<html></html>",
                ".env", "FOO=bar")));
        assertThat(dotEnv.valid()).isFalse();
        assertThat(dotEnv.errors()).anyMatch(e -> e.contains(".env"));

        // 拦截疑似 sk- API 密钥特征
        DistValidator.ValidationResult secret = validator.validate(createTarGz(Map.of(
                "index.html", "<html></html>",
                "assets/app.js", "const k = 'sk-test1234567890abcdef';")));
        assertThat(secret.valid()).isFalse();
        assertThat(secret.errors()).anyMatch(e -> e.contains("API Key"));

        // 拦截 Zip-Slip 路径穿越
        DistValidator.ValidationResult slip = validator.validate(createTarGz(Map.of(
                "index.html", "<html></html>",
                "../../evil.txt", "pwn")));
        assertThat(slip.valid()).isFalse();
        assertThat(slip.errors()).anyMatch(e -> e.contains("非法路径"));
    }

    /**
     * 构造测试用 tar.gz 压缩字节数组。
     */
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
