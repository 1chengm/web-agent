package com.mcc.webagent.strategy.sandbox;

import com.mcc.webagent.agent.sandbox.BoundedAgentRunSandboxClient;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.extensions.sandbox.agentrun.AgentRunFilesystemSpec;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxClientOptions;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * 阿里云 AgentRun（FC 3.0 MicroVM）云沙箱策略（{@code provider = "agentrun"}）：
 * 仅透传必填认证与模板参数，超时、重试及空闲休眠回收全部沿用 SDK 官方默认值，
 * 并通过 {@link BoundedAgentRunSandboxClient} 补齐分片大文件收发与有界排除快照，与 Docker 模式保持一致体验。
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Component
@RequiredArgsConstructor
public class AgentRunSandboxStrategy implements SandboxProviderStrategy {

    public static final String PROVIDER = "agentrun";

    /**
     * 阿里云官方 AIO 沙箱默认以非 root 用户 {@code user} 运行，无权在根目录 {@code /} 创建 {@code /workspace}；
     * 默认落盘到所有用户均可写的 {@code /tmp/workspace}（显式配置了 NAS/自定义目录时原样透传）。
     */
    public static final String DEFAULT_WORKSPACE_ROOT = "/tmp/workspace";

    private final WebAgentProperties properties;

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public void validateConfig() {
        WebAgentProperties.Sandbox.AgentRun cfg = properties.getSandbox().getAgentrun();
        Assert.notNull(cfg, "已启用 agentrun 沙箱，但缺少 webagent.sandbox.agentrun 配置");
        Assert.hasText(cfg.getApiKey(), "已启用 agentrun 沙箱，缺少必填配置：WEBAGENT_SANDBOX_AGENTRUN_API_KEY");
        Assert.hasText(cfg.getTemplateName(), "已启用 agentrun 沙箱，缺少必填配置：WEBAGENT_SANDBOX_AGENTRUN_TEMPLATE_NAME");
        Assert.hasText(cfg.getMcpServerUrl(), "已启用 agentrun 沙箱，缺少必填配置：WEBAGENT_SANDBOX_AGENTRUN_MCP_SERVER_URL");
        boolean hasEndpoint = StringUtils.hasText(cfg.getDataPlaneBaseUrl())
                || (StringUtils.hasText(cfg.getAccountId()) && StringUtils.hasText(cfg.getRegion()));
        Assert.state(hasEndpoint,
                "已启用 agentrun 沙箱，请配置 WEBAGENT_SANDBOX_AGENTRUN_ACCOUNT_ID + WEBAGENT_SANDBOX_AGENTRUN_REGION，"
                        + "或显式配置 WEBAGENT_SANDBOX_AGENTRUN_DATA_PLANE_BASE_URL");
    }

    @Override
    public SandboxFilesystemSpec createSpec() {
        validateConfig();
        WebAgentProperties.Sandbox sandboxCfg = properties.getSandbox();
        WebAgentProperties.Sandbox.AgentRun cfg = sandboxCfg.getAgentrun();
        String workspaceRoot = resolveWorkspaceRoot(sandboxCfg.getWorkspaceRoot());

        AgentRunSandboxClientOptions clientOptions = new AgentRunSandboxClientOptions()
                .setApiKey(cfg.getApiKey().trim())
                .setTemplateName(cfg.getTemplateName().trim())
                .setMcpServerUrl(cfg.getMcpServerUrl().trim())
                .setWorkspaceRoot(workspaceRoot);

        AgentRunFilesystemSpec spec = new AgentRunFilesystemSpec()
                .apiKey(cfg.getApiKey().trim())
                .templateName(cfg.getTemplateName().trim())
                .mcpServerUrl(cfg.getMcpServerUrl().trim())
                .workspaceRoot(workspaceRoot);

        if (StringUtils.hasText(cfg.getAccountId())) {
            String accountId = cfg.getAccountId().trim();
            spec.accountId(accountId);
            clientOptions.setAccountId(accountId);
        }
        if (StringUtils.hasText(cfg.getRegion())) {
            String region = cfg.getRegion().trim();
            spec.region(region);
            clientOptions.setRegion(region);
        }
        if (StringUtils.hasText(cfg.getDataPlaneBaseUrl())) {
            String baseUrl = cfg.getDataPlaneBaseUrl().trim();
            spec.dataPlaneBaseUrl(baseUrl);
            clientOptions.setDataPlaneBaseUrl(baseUrl);
        }
        spec.client(new BoundedAgentRunSandboxClient(clientOptions));
        return spec;
    }

    static String resolveWorkspaceRoot(String configuredRoot) {
        if (!StringUtils.hasText(configuredRoot) || "/workspace".equals(configuredRoot.trim())) {
            return DEFAULT_WORKSPACE_ROOT;
        }
        return configuredRoot.trim();
    }
}
