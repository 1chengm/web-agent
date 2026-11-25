package com.mcc.webagent.config;

import com.mcc.webagent.site.MinioObjectStorageAdapter;
import com.mcc.webagent.site.ObjectStoragePort;
import io.minio.MinioClient;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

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
    public ObjectStoragePort objectStoragePort(MinioClient minioClient) {
        return new MinioObjectStorageAdapter(minioClient);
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
