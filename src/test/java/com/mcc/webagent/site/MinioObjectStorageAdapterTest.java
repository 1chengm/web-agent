package com.mcc.webagent.site;

import io.minio.MinioClient;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MinioObjectStorageAdapterTest {

    private final MinioObjectStorageAdapter adapter = new MinioObjectStorageAdapter(
            MinioClient.builder()
                    .endpoint("http://localhost:9000")
                    .credentials("testaccess", "testsecret")
                    .build());

    @Test
    void rejectsInvalidInputsWithStorageException() {
        byte[] sample = "hello".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> adapter.putBytes("web-agent", "k.txt", null, "text/plain"))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("data");

        assertThatThrownBy(() -> adapter.putBytes(" ", "k.txt", sample, "text/plain"))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("bucket");

        assertThatThrownBy(() -> adapter.putBytes("web-agent", "", sample, "text/plain"))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("objectKey");

        assertThatThrownBy(() -> adapter.putBytes("AB", "k.txt", sample, "text/plain"))
                .isInstanceOf(StorageException.class);

        assertThatThrownBy(() -> adapter.putObject("web-agent", "k.txt", null, 0L, "text/plain"))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("data");

        assertThatThrownBy(() -> adapter.putObject(" ", "k.txt", new ByteArrayInputStream(sample), sample.length, null))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("bucket");

        assertThatThrownBy(() -> adapter.ensureBucket(" "))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("bucket");

        assertThatThrownBy(() -> adapter.getObject("web-agent", null))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("objectKey");

        assertThatThrownBy(() -> adapter.exists("", "k.txt"))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("bucket");

        assertThatThrownBy(() -> adapter.deleteObject("web-agent", "  "))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("objectKey");
    }
}
