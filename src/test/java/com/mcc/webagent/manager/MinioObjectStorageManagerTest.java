package com.mcc.webagent.manager;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import io.minio.MinioClient;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MinioObjectStorageManagerTest {

    private final MinioObjectStorageManager manager = new MinioObjectStorageManager(
            MinioClient.builder()
                    .endpoint("http://localhost:9000")
                    .credentials("testaccess", "testsecret")
                    .build());

    @Test
    void rejectsInvalidInputsWithBusinessException() {
        byte[] sample = "hello".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> manager.putBytes("web-agent", "k.txt", null, "text/plain"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("data")
                .satisfies(e -> assertThat(((BusinessException) e).getErrorCode())
                        .isEqualTo(ErrorCodeEnum.INVALID_PARAM));

        assertThatThrownBy(() -> manager.putBytes(" ", "k.txt", sample, "text/plain"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("bucket");

        assertThatThrownBy(() -> manager.putBytes("web-agent", "", sample, "text/plain"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("objectKey");

        assertThatThrownBy(() -> manager.putBytes("AB", "k.txt", sample, "text/plain"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getErrorCode())
                        .isEqualTo(ErrorCodeEnum.INVALID_PARAM));

        assertThatThrownBy(() -> manager.putObject("web-agent", "k.txt", null, 0L, "text/plain"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("data");

        assertThatThrownBy(() -> manager.putObject(" ", "k.txt", new ByteArrayInputStream(sample), sample.length, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("bucket");

        assertThatThrownBy(() -> manager.ensureBucket(" "))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("bucket");

        assertThatThrownBy(() -> manager.getObject("web-agent", null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("objectKey");

        assertThatThrownBy(() -> manager.exists("", "k.txt"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("bucket");

        assertThatThrownBy(() -> manager.deleteObject("web-agent", "  "))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("objectKey");
    }
}
