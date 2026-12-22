package com.mcc.webagent.strategy.sandbox;

import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 沙箱执行引擎纯策略路由执行器（对齐 {@code MailSenderExecutor}）：
 * 按 {@code webagent.sandbox.provider} 路由到具体 {@link SandboxProviderStrategy}，
 * 统一装配会话级隔离、分布式快照守卫与并发上限解析；构造期调用一次 {@code createSpec()} 实现配置快速失败。
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Component
@Slf4j
public class SandboxProviderExecutor {

    private final WebAgentProperties properties;
    private final DistributedStore distributedStore;
    private final Map<String, SandboxProviderStrategy> strategies;

    public SandboxProviderExecutor(
            WebAgentProperties properties,
            DistributedStore distributedStore,
            List<SandboxProviderStrategy> strategyList) {
        this.properties = properties;
        this.distributedStore = distributedStore;
        Map<String, SandboxProviderStrategy> map = new LinkedHashMap<>();
        if (strategyList != null) {
            for (SandboxProviderStrategy strategy : strategyList) {
                if (strategy != null && StringUtils.hasText(strategy.provider())) {
                    map.put(strategy.provider().trim().toLowerCase(Locale.ROOT), strategy);
                }
            }
        }
        this.strategies = Map.copyOf(map);

        SandboxProviderStrategy active = resolveStrategy();
        active.createSpec();
        log.info("Task 沙箱引擎已就绪：provider={}, maxConcurrent={}", active.provider(), resolveMaxConcurrent());
    }

    public SandboxProviderStrategy resolveStrategy() {
        String configured = properties.getSandbox().getProvider();
        String provider = StringUtils.hasText(configured)
                ? configured.trim().toLowerCase(Locale.ROOT)
                : DockerSandboxStrategy.PROVIDER;
        SandboxProviderStrategy strategy = strategies.get(provider);
        if (strategy == null) {
            throw new IllegalArgumentException(
                    "不支持的沙箱引擎 webagent.sandbox.provider=" + provider + "（已注册：" + strategies.keySet() + "）");
        }
        return strategy;
    }

    /**
     * 解析当前引擎生效的全局最大并发沙箱数：优先取 {@code webagent.sandbox.max-concurrent.<provider>}，未配则回退策略默认值。
     */
    public int resolveMaxConcurrent() {
        SandboxProviderStrategy strategy = resolveStrategy();
        Map<String, Integer> configured = properties.getSandbox().getMaxConcurrent();
        Integer limit = configured != null ? configured.get(strategy.provider()) : null;
        return (limit != null && limit > 0) ? limit : strategy.defaultMaxConcurrent();
    }

    public SandboxFilesystemSpec resolveSpec() {
        SandboxFilesystemSpec spec = resolveStrategy().createSpec();
        spec.isolationScope(IsolationScope.SESSION);
        if (distributedStore != null) {
            if (distributedStore.sandboxSnapshotSpec() != null) {
                spec.snapshotSpec(distributedStore.sandboxSnapshotSpec());
            }
            if (distributedStore.sandboxExecutionGuard() != null) {
                spec.executionGuard(distributedStore.sandboxExecutionGuard());
            }
        }
        return spec;
    }

    /**
     * 解析当前生效沙箱引擎的精简环境能力卡片（委托至具体策略实现）。
     */
    public String resolveEnvironmentGuide() {
        String guide = resolveStrategy().environmentGuide();
        return StringUtils.hasText(guide) ? guide.trim() : "";
    }
}
