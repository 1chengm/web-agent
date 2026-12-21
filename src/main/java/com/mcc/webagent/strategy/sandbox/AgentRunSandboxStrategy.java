package com.mcc.webagent.strategy.sandbox;

import com.mcc.webagent.agent.sandbox.BoundedAgentRunSandboxClient;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.extensions.sandbox.agentrun.AgentRunFilesystemSpec;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxClientOptions;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import lombok.RequiredArgsConstructor;
import okhttp3.OkHttpClient;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * 阿里云 AgentRun（FC 3.0 MicroVM）云沙箱策略（{@code provider = "agentrun"}）：
 * 复用单例 {@link OkHttpClient} 连接池，委托 SDK 原生 {@link AgentRunSandboxClientOptions#validate()} 完成配置校验，
 * 默认工作区落盘至所有非 root 用户均可写的 {@value #DEFAULT_WORKSPACE_ROOT}（显式配置时原样透传）。
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Component
@RequiredArgsConstructor
public class AgentRunSandboxStrategy implements SandboxProviderStrategy {

    public static final String PROVIDER = "agentrun";
    public static final String DEFAULT_WORKSPACE_ROOT = "/tmp/workspace";
    public static final int DEFAULT_MAX_CONCURRENT = 10;

    private final WebAgentProperties properties;
    private volatile OkHttpClient sharedHttpClient;

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public int defaultMaxConcurrent() {
        return DEFAULT_MAX_CONCURRENT;
    }

    @Override
    public SandboxFilesystemSpec createSpec() {
        WebAgentProperties.Sandbox sandboxCfg = properties.getSandbox();
        WebAgentProperties.Sandbox.AgentRun cfg = sandboxCfg.getAgentrun();
        Assert.notNull(cfg, "已启用 agentrun 沙箱，但缺少 webagent.sandbox.agentrun 配置");

        String workspaceRoot = StringUtils.hasText(sandboxCfg.getWorkspaceRoot())
                ? sandboxCfg.getWorkspaceRoot().trim()
                : DEFAULT_WORKSPACE_ROOT;

        AgentRunFilesystemSpec spec = new AgentRunFilesystemSpec().workspaceRoot(workspaceRoot);
        if (StringUtils.hasText(cfg.getApiKey())) {
            spec.apiKey(cfg.getApiKey().trim());
        }
        if (StringUtils.hasText(cfg.getTemplateName())) {
            spec.templateName(cfg.getTemplateName().trim());
        }
        if (StringUtils.hasText(cfg.getMcpServerUrl())) {
            spec.mcpServerUrl(cfg.getMcpServerUrl().trim());
        }
        if (StringUtils.hasText(cfg.getAccountId())) {
            spec.accountId(cfg.getAccountId().trim());
        }
        if (StringUtils.hasText(cfg.getRegion())) {
            spec.region(cfg.getRegion().trim());
        }
        if (StringUtils.hasText(cfg.getDataPlaneBaseUrl())) {
            spec.dataPlaneBaseUrl(cfg.getDataPlaneBaseUrl().trim());
        }

        AgentRunSandboxClientOptions options =
                (AgentRunSandboxClientOptions) spec.toSandboxContext().getClientOptions();
        options.validate();
        options.getResolvedDataPlaneBaseUrl();
        options.setHttpClient(getSharedHttpClient(options));
        spec.client(new BoundedAgentRunSandboxClient(options));
        return spec;
    }

    private OkHttpClient getSharedHttpClient(AgentRunSandboxClientOptions options) {
        OkHttpClient existing = sharedHttpClient;
        if (existing == null) {
            synchronized (this) {
                existing = sharedHttpClient;
                if (existing == null) {
                    existing = BoundedAgentRunSandboxClient.createSharedHttpClient(
                            options.getConnectTimeoutSeconds(), options.getReadTimeoutSeconds());
                    sharedHttpClient = existing;
                }
            }
        }
        return existing;
    }
}
