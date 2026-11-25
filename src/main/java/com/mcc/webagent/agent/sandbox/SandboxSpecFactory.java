package com.mcc.webagent.agent.sandbox;

import com.mcc.webagent.common.enums.SandboxProfileEnum;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 基于沙箱场景配置的 Docker 沙箱规格工厂。
 * 统一封装容器镜像、CPU/内存限额、白名单环境变量过滤及显式 {@link IsolationScope#SESSION} 隔离策略。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Component
public class SandboxSpecFactory {

    private static final String ENV_CI_KEY = "CI";
    private static final String ENV_CI_VALUE = "1";

    /**
     * 禁止透传进入构建沙箱容器的环境变量黑名单（含 NODE_ENV 与各类密钥）。
     */
    private static final Set<String> BLOCKED_ENV_KEYS = Set.of(
            "NODE_ENV",
            "DASHSCOPE_API_KEY",
            "OPENAI_API_KEY",
            "OPENAI-API",
            "MINIO_SECRET_KEY",
            "MINIO_ACCESS_KEY",
            "SPRING_DATASOURCE_PASSWORD",
            "SPRING_DATA_REDIS_PASSWORD",
            "JWT_SECRET");

    private final WebAgentProperties.Sandbox sandboxProps;
    private final DistributedStore distributedStore;

    @Autowired
    public SandboxSpecFactory(
            WebAgentProperties properties,
            ObjectProvider<DistributedStore> distributedStoreProvider) {
        this(properties.getSandbox(), distributedStoreProvider.getIfAvailable());
    }

    public SandboxSpecFactory(WebAgentProperties.Sandbox sandboxProps, DistributedStore distributedStore) {
        this.sandboxProps = sandboxProps;
        this.distributedStore = distributedStore;
    }

    /**
     * 创建指定沙箱配置对应的 {@link SandboxContext}。
     *
     * @param profile 沙箱运行配置枚举
     * @return 沙箱上下文
     */
    public SandboxContext createSandboxContext(SandboxProfileEnum profile) {
        return createDockerSpec(profile).toSandboxContext();
    }

    /**
     * 构建指定沙箱配置对应的 {@link DockerFilesystemSpec}。
     *
     * @param profile 沙箱运行配置枚举
     * @return Docker 文件系统沙箱规格对象
     */
    public DockerFilesystemSpec createDockerSpec(SandboxProfileEnum profile) {
        if (profile != SandboxProfileEnum.WEB_APP) {
            throw new UnsupportedOperationException("当前阶段未启用该沙箱配置: " + profile);
        }

        DockerFilesystemSpec spec = new DockerFilesystemSpec()
                .client(new StdinDockerSandboxClient())
                .image(sandboxProps.getImage())
                .workspaceRoot(sandboxProps.getWorkspaceRoot())
                .cpuCount(sandboxProps.getCpuCount())
                .memorySizeBytes(sandboxProps.getMemorySizeBytes())
                .environment(buildAllowListedEnv());

        if (sandboxProps.getNetwork() != null && !sandboxProps.getNetwork().isBlank()) {
            spec.network(sandboxProps.getNetwork().trim());
        }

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
     * 按严格白名单过滤容器环境变量，强制注入 {@code CI=1} 并剔除 {@code NODE_ENV} 及密钥变量。
     *
     * @return 安全的容器环境变量映射表
     */
    public Map<String, String> buildAllowListedEnv() {
        Map<String, String> safe = new LinkedHashMap<>(8);
        safe.put(ENV_CI_KEY, ENV_CI_VALUE);
        if (sandboxProps.getEnv() == null) {
            return safe;
        }
        for (Map.Entry<String, String> entry : sandboxProps.getEnv().entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank() || entry.getValue() == null) {
                continue;
            }
            String upper = key.trim().toUpperCase(Locale.ROOT);
            if (isBlockedEnvKey(upper)) {
                continue;
            }
            safe.put(key.trim(), entry.getValue());
        }
        return safe;
    }

    private static boolean isBlockedEnvKey(String upperKey) {
        return BLOCKED_ENV_KEYS.contains(upperKey)
                || upperKey.contains("SECRET")
                || upperKey.contains("PASSWORD")
                || upperKey.contains("API_KEY")
                || upperKey.contains("TOKEN");
    }
}
