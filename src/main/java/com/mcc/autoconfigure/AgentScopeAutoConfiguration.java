package com.mcc.autoconfigure;

import com.aliyun.oss.OSS;
import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.agent.skill.EnabledSkillRepositoryDecorator;
import com.mcc.webagent.agent.skill.LazyPostgresSkillRepository;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.extensions.jdbc.JdbcDistributedStore;
import io.agentscope.extensions.oss.OssSnapshotSpec;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;

@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@EnableConfigurationProperties(WebAgentProperties.class)
@Slf4j
public class AgentScopeAutoConfiguration {

    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public DistributedStore distributedStore(
            DataSource dataSource,
            ObjectProvider<OSS> ossClientProvider,
            WebAgentProperties properties) {
        JdbcDistributedStore jdbcStore = JdbcDistributedStore.create(dataSource);
        OSS ossClient = ossClientProvider.getIfAvailable();
        WebAgentProperties.Storage.Oss ossCfg = properties.getStorage() != null ? properties.getStorage().getOss() : null;
        if (ossClient != null && ossCfg != null && StringUtils.hasText(ossCfg.getBucket())) {
            String bucket = ossCfg.getBucket().trim();
            String prefix = resolveSnapshotPrefix(properties);
            SandboxSnapshotSpec ossSnapshotSpec = new OssSnapshotSpec(ossClient, bucket, prefix);
            log.info("AgentScope 沙箱快照存储已切换至阿里云 OSS：bucket={}, prefix={}", bucket, prefix);
            return DistributedStore.builder()
                    .agentStateStore(jdbcStore.agentStateStore())
                    .baseStore(jdbcStore.baseStore())
                    .sandboxExecutionGuard(jdbcStore.sandboxExecutionGuard())
                    .sandboxSnapshotSpec(ossSnapshotSpec)
                    .build();
        }
        return jdbcStore;
    }

    @Bean
    @ConditionalOnBean(DistributedStore.class)
    @ConditionalOnMissingBean
    public SharedUserMemoryStore sharedUserMemoryStore(DistributedStore distributedStore) {
        return new SharedUserMemoryStore(distributedStore.baseStore());
    }

    /**
     * 平台统一 PostgreSQL Skill 读写仓库（具体类型 Bean 供 {@code SkillRepositoryManager} 类型安全注入，零 {@code @Qualifier}）。
     */
    @Bean
    @ConditionalOnMissingBean(LazyPostgresSkillRepository.class)
    public LazyPostgresSkillRepository postgresSkillRepository(
            ObjectProvider<DataSource> dataSourceProvider, WebAgentProperties properties) {
        WebAgentProperties.Skill cfg = properties.getSkill();
        return new LazyPostgresSkillRepository(
                dataSourceProvider.getIfAvailable(),
                cfg.getSchemaName(),
                cfg.getSkillsTableName(),
                cfg.getResourcesTableName());
    }

    /**
     * 运行时默认 Skill 仓库（自动过滤已启用的 Skill，标为 {@code @Primary} 供业务按 {@code AgentSkillRepository} 类型直接注入）。
     */
    @Bean
    @Primary
    @ConditionalOnMissingBean(EnabledSkillRepositoryDecorator.class)
    public AgentSkillRepository skillRepository(LazyPostgresSkillRepository postgresSkillRepository) {
        return new EnabledSkillRepositoryDecorator(postgresSkillRepository);
    }

    private static String resolveSnapshotPrefix(WebAgentProperties properties) {
        WebAgentProperties.Storage.Oss oss = properties.getStorage() != null ? properties.getStorage().getOss() : null;
        if (oss != null && StringUtils.hasText(oss.getSnapshotPrefix())) {
            return oss.getSnapshotPrefix().trim();
        }
        return "sandbox-snapshots/";
    }
}
