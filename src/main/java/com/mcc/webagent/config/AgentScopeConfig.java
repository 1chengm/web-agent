package com.mcc.webagent.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Enables {@link WebAgentProperties} binding for application configuration.
 * {@code DistributedStore} and {@code SharedUserMemoryStore} beans are registered via
 * {@code com.mcc.autoconfigure.AgentScopeAutoConfiguration} after {@code DataSourceAutoConfiguration}.
 */
@Configuration
@EnableConfigurationProperties(WebAgentProperties.class)
public class AgentScopeConfig {
}
