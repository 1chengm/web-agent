package com.mcc.webagent.config;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.mcc.webagent.manager.AliyunOssObjectStorageManager;
import com.mcc.webagent.manager.MinioObjectStorageManager;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.manager.UnavailableObjectStorageManager;
import io.minio.MinioClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * 统一对象存储客户端与 {@link ObjectStorageManager} 条件装配配置类：
 * <ul>
 *   <li>{@code webagent.storage.provider=oss} 且凭据完整时注册阿里云 {@link OSS} 与 {@link AliyunOssObjectStorageManager}；</li>
 *   <li>{@code webagent.storage.provider=minio}（默认，兼容本地开发）且凭据完整时注册 {@link MinioClient} 与 {@link MinioObjectStorageManager}；</li>
 *   <li>凭据缺失时自动注册 {@link UnavailableObjectStorageManager} 兜底。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Configuration
public class MinioConfig {

    @Bean(destroyMethod = "shutdown")
    @Conditional(OssCredentialsCondition.class)
    public OSS aliyunOssClient(WebAgentProperties properties) {
        WebAgentProperties.Storage.Oss oss = properties.getStorage().getOss();
        String endpoint = oss.getEndpoint().trim();
        if (!endpoint.startsWith("http://") && !endpoint.startsWith("https://")) {
            endpoint = "https://" + endpoint;
        }
        return new OSSClientBuilder().build(
                endpoint, oss.getAccessKeyId().trim(), oss.getAccessKeySecret().trim());
    }

    @Bean
    @Conditional(OssCredentialsCondition.class)
    public ObjectStorageManager aliyunOssObjectStorageManager(OSS ossClient, WebAgentProperties properties) {
        return new AliyunOssObjectStorageManager(ossClient, properties.getStorage().getOss().getBucket().trim());
    }

    @Bean
    @Conditional(MinioCredentialsCondition.class)
    public MinioClient minioClient(WebAgentProperties properties) {
        WebAgentProperties.Minio minio = properties.getMinio();
        return MinioClient.builder()
                .endpoint(minio.getEndpoint())
                .credentials(minio.getAccessKey(), minio.getSecretKey())
                .build();
    }

    @Bean
    @Conditional(MinioCredentialsCondition.class)
    public ObjectStorageManager objectStorageManager(MinioClient minioClient, WebAgentProperties properties) {
        return new MinioObjectStorageManager(minioClient, properties.getMinio().getBucket());
    }

    @Bean
    @ConditionalOnMissingBean(ObjectStorageManager.class)
    public ObjectStorageManager unavailableObjectStorageManager() {
        return new UnavailableObjectStorageManager();
    }

    static class OssCredentialsCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Binder binder = Binder.get(context.getEnvironment());
            String provider = binder.bind("webagent.storage.provider", String.class).orElse("minio");
            if (!"oss".equalsIgnoreCase(provider.trim())) {
                return ConditionOutcome.noMatch("webagent.storage.provider is not oss");
            }
            String endpoint = binder.bind("webagent.storage.oss.endpoint", String.class).orElse("");
            String accessKeyId = binder.bind("webagent.storage.oss.access-key-id", String.class).orElse("");
            String accessKeySecret = binder.bind("webagent.storage.oss.access-key-secret", String.class).orElse("");
            String bucket = binder.bind("webagent.storage.oss.bucket", String.class).orElse("");
            if (!endpoint.isBlank() && !accessKeyId.isBlank() && !accessKeySecret.isBlank() && !bucket.isBlank()) {
                return ConditionOutcome.match("Aliyun OSS storage credentials are configured");
            }
            return ConditionOutcome.noMatch("Aliyun OSS endpoint, credentials or bucket is missing");
        }
    }

    static class MinioCredentialsCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Binder binder = Binder.get(context.getEnvironment());
            String provider = binder.bind("webagent.storage.provider", String.class).orElse("minio");
            if ("oss".equalsIgnoreCase(provider.trim())) {
                return ConditionOutcome.noMatch("webagent.storage.provider is oss");
            }
            String accessKey = binder.bind("webagent.minio.access-key", String.class).orElse("");
            String secretKey = binder.bind("webagent.minio.secret-key", String.class).orElse("");
            if (!accessKey.isBlank() && !secretKey.isBlank()) {
                return ConditionOutcome.match("MinIO access-key and secret-key are configured");
            }
            return ConditionOutcome.noMatch("MinIO access-key or secret-key is missing/blank");
        }
    }
}
