package com.mcc.webagent.config;

import com.mcc.webagent.manager.MinioObjectStorageManager;
import com.mcc.webagent.manager.ObjectStorageManager;
import io.minio.MinioClient;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * MinIO 对象存储客户端与 {@link ObjectStorageManager} 条件装配配置类。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Configuration
@Conditional(MinioConfig.MinioCredentialsCondition.class)
public class MinioConfig {

    @Bean
    public MinioClient minioClient(WebAgentProperties properties) {
        WebAgentProperties.Minio minio = properties.getMinio();
        return MinioClient.builder()
                .endpoint(minio.getEndpoint())
                .credentials(minio.getAccessKey(), minio.getSecretKey())
                .build();
    }

    @Bean
    public ObjectStorageManager objectStorageManager(MinioClient minioClient) {
        return new MinioObjectStorageManager(minioClient);
    }

    static class MinioCredentialsCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Binder binder = Binder.get(context.getEnvironment());
            String accessKey = binder.bind("webagent.minio.access-key", String.class).orElse("");
            String secretKey = binder.bind("webagent.minio.secret-key", String.class).orElse("");
            if (!accessKey.isBlank() && !secretKey.isBlank()) {
                return ConditionOutcome.match("MinIO access-key and secret-key are configured");
            }
            return ConditionOutcome.noMatch("MinIO access-key or secret-key is missing/blank");
        }
    }
}
