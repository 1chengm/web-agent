package com.mcc.webagent.config;

import com.aliyun.oss.OSS;
import com.mcc.webagent.manager.AliyunOssObjectStorageManager;
import com.mcc.webagent.manager.MinioObjectStorageManager;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.manager.UnavailableObjectStorageManager;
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
    void registersUnavailableFallbackWhenCredentialsMissingOrPartial() {
        contextRunner.run(ctx -> {
            assertThat(ctx).doesNotHaveBean(MinioClient.class);
            assertThat(ctx).doesNotHaveBean(OSS.class);
            assertThat(ctx).hasSingleBean(ObjectStorageManager.class);
            assertThat(ctx.getBean(ObjectStorageManager.class))
                    .isInstanceOf(UnavailableObjectStorageManager.class)
                    .satisfies(m -> assertThat(m.isAvailable()).isFalse());
        });

        contextRunner
                .withPropertyValues("webagent.minio.access-key=admin", "webagent.minio.secret-key=   ")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(MinioClient.class);
                    assertThat(ctx).hasSingleBean(ObjectStorageManager.class);
                    assertThat(ctx.getBean(ObjectStorageManager.class))
                            .isInstanceOf(UnavailableObjectStorageManager.class);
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
                    assertThat(ctx).doesNotHaveBean(OSS.class);
                    assertThat(ctx).hasSingleBean(ObjectStorageManager.class);
                    assertThat(ctx.getBean(ObjectStorageManager.class))
                            .isInstanceOf(MinioObjectStorageManager.class)
                            .satisfies(m -> assertThat(m.isAvailable()).isTrue());
                });
    }

    @Test
    void registersAliyunOssClientWhenProviderIsOss() {
        contextRunner
                .withPropertyValues(
                        "webagent.storage.provider=oss",
                        "webagent.storage.oss.endpoint=oss-cn-hangzhou.aliyuncs.com",
                        "webagent.storage.oss.access-key-id=ak-test",
                        "webagent.storage.oss.access-key-secret=sk-test",
                        "webagent.storage.oss.bucket=epsilon-prod")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(OSS.class);
                    assertThat(ctx).doesNotHaveBean(MinioClient.class);
                    assertThat(ctx).hasSingleBean(ObjectStorageManager.class);
                    assertThat(ctx.getBean(ObjectStorageManager.class))
                            .isInstanceOf(AliyunOssObjectStorageManager.class)
                            .satisfies(m -> assertThat(m.isAvailable()).isTrue());
                });

        contextRunner
                .withPropertyValues(
                        "webagent.storage.provider=oss",
                        "webagent.storage.oss.endpoint=oss-cn-hangzhou.aliyuncs.com",
                        "webagent.minio.access-key=admin",
                        "webagent.minio.secret-key=secret")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(OSS.class);
                    assertThat(ctx).doesNotHaveBean(MinioClient.class);
                    assertThat(ctx.getBean(ObjectStorageManager.class))
                            .isInstanceOf(UnavailableObjectStorageManager.class);
                });
    }
}
