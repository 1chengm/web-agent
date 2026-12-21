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
 * 仅负责按 {@code webagent.sandbox.provider} 路由到具体 {@link SandboxProviderStrategy}
 * 并统一挂接隔离范围、工作区静态投影（{@code .skills-cache} / {@code uploads}）与分布式快照守卫，零业务编排逻辑。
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
        active.validateConfig();
        log.info("Task 沙箱引擎已就绪：provider={}", active.provider());
    }

    /**
     * 解析当前生效的沙箱策略实现；若配置了未知 provider 立即快速失败。
     */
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
     * 构建当前生效引擎的 {@link SandboxFilesystemSpec}，并统一装配会话级隔离与分布式快照守卫（工作区静态投影沿用框架默认配置）。
     */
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
}
