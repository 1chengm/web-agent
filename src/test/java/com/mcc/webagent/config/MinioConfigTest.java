package com.mcc.webagent.config;

import com.mcc.webagent.manager.ObjectStorageManager;
import io.minio.MinioClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class MinioConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestPropsConfig.class, MinioConfig.class);

    @EnableConfigurationProperties(WebAgentProperties.class)
    static class TestPropsConfig {
    }

    @Test
    void skipsBeansWhenCredentialsMissingOrPartial() {
        contextRunner.run(ctx -> {
            assertThat(ctx).doesNotHaveBean(MinioClient.class);
            assertThat(ctx).doesNotHaveBean(ObjectStorageManager.class);
        });

        contextRunner
                .withPropertyValues("webagent.minio.access-key=admin", "webagent.minio.secret-key=   ")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(MinioClient.class);
                    assertThat(ctx).doesNotHaveBean(ObjectStorageManager.class);
                });
    }

    @Test
    void registersBeansWhenBothCredentialsPresentIncludingSingleQuotes() {
        contextRunner
                .withPropertyValues(
                        "webagent.minio.endpoint=http://localhost:9000",
                        "webagent.minio.access-key=user'name",
                        "webagent.minio.secret-key=sec'ret")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(MinioClient.class);
                    assertThat(ctx).hasSingleBean(ObjectStorageManager.class);
                });
    }
}
