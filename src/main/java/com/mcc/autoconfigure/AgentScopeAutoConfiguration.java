package com.mcc.autoconfigure;

import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.extensions.jdbc.JdbcDistributedStore;
import io.agentscope.harness.agent.DistributedStore;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;

import javax.sql.DataSource;

@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@EnableConfigurationProperties(WebAgentProperties.class)
public class AgentScopeAutoConfiguration {

    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public DistributedStore distributedStore(DataSource dataSource) {
        return JdbcDistributedStore.create(dataSource);
    }

    @Bean
    @ConditionalOnBean(DistributedStore.class)
    @ConditionalOnMissingBean
    public SharedUserMemoryStore sharedUserMemoryStore(DistributedStore distributedStore) {
        return new SharedUserMemoryStore(distributedStore.baseStore());
    }
}
