package com.mcc.webagent.strategy.sandbox;

import com.mcc.webagent.agent.sandbox.BoundedAgentRunSandboxClient;
import com.mcc.webagent.agent.sandbox.StdinDockerSandboxClient;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.extensions.sandbox.agentrun.AgentRunFilesystemSpec;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxClientOptions;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link SandboxProviderExecutor}、{@link DockerSandboxStrategy} 与 {@link AgentRunSandboxStrategy} 单元测试：
 * 验证纯策略路由、Docker 1C/1GB 默认配额、AgentRun 最小必填校验（无 InitializingBean）及开闭原则扩展能力。
 *
 * @author web-agent
 * @since 2026-12-22
 */
class SandboxProviderExecutorTest {

    private static SandboxProviderExecutor createExecutor(WebAgentProperties props) {
        return new SandboxProviderExecutor(
                props,
                null,
                List.of(new DockerSandboxStrategy(props), new AgentRunSandboxStrategy(props)));
    }

    @Test
    void defaultsToDockerWithOneCpuAndOneGigabyteMemory() {
        WebAgentProperties props = new WebAgentProperties();
        SandboxProviderExecutor executor = createExecutor(props);

        assertThat(executor.resolveStrategy()).isInstanceOf(DockerSandboxStrategy.class);
        assertThat(executor.resolveMaxConcurrent()).isEqualTo(2);
        SandboxFilesystemSpec spec = executor.resolveSpec();
        assertThat(spec).isInstanceOf(DockerFilesystemSpec.class);

        SandboxContext context = spec.toSandboxContext();
        assertThat(context.getClient()).isInstanceOf(StdinDockerSandboxClient.class);
        DockerSandboxClientOptions options = (DockerSandboxClientOptions) context.getClientOptions();
        assertThat(options.getCpuCount()).isEqualTo(1L);
        assertThat(options.getMemorySizeBytes()).isEqualTo(1L << 30);
    }

    @Test
    void switchesToAgentRunAndPreservesSdkDefaultTimeouts() {
        WebAgentProperties props = new WebAgentProperties();
        props.getSandbox().setProvider("agentrun");
        props.getSandbox().getAgentrun().setApiKey("ak-test-secret");
        props.getSandbox().getAgentrun().setAccountId("1234567890");
        props.getSandbox().getAgentrun().setRegion("cn-beijing");
        props.getSandbox().getAgentrun().setTemplateName("task-sandbox-v1");
        props.getSandbox().getAgentrun().setMcpServerUrl("https://mcp.example.aliyuncs.com");

        SandboxProviderExecutor executor = createExecutor(props);
        assertThat(executor.resolveStrategy()).isInstanceOf(AgentRunSandboxStrategy.class);
        assertThat(executor.resolveMaxConcurrent()).isEqualTo(10);

        SandboxFilesystemSpec spec = executor.resolveSpec();
        assertThat(spec).isInstanceOf(AgentRunFilesystemSpec.class);

        SandboxContext context = spec.toSandboxContext();
        assertThat(context.getClient()).isInstanceOf(BoundedAgentRunSandboxClient.class);
        AgentRunSandboxClientOptions options = (AgentRunSandboxClientOptions) context.getClientOptions();
        assertThat(options.getApiKey()).isEqualTo("ak-test-secret");
        assertThat(options.getAccountId()).isEqualTo("1234567890");
        assertThat(options.getRegion()).isEqualTo("cn-beijing");
        assertThat(options.getTemplateName()).isEqualTo("task-sandbox-v1");
        assertThat(options.getMcpServerUrl()).isEqualTo("https://mcp.example.aliyuncs.com");
        assertThat(options.getWorkspaceRoot()).isEqualTo(AgentRunSandboxStrategy.DEFAULT_WORKSPACE_ROOT);
        assertThat(options.getConnectTimeoutSeconds()).isEqualTo(30);
        assertThat(options.getReadTimeoutSeconds()).isEqualTo(180);
        assertThat(options.getMaxRetries()).isEqualTo(3);
        assertThat(options.getSandboxIdleTimeoutSeconds()).isEqualTo(1800);
        assertThatCode(options::validate).doesNotThrowAnyException();
        assertThat(options.getResolvedDataPlaneBaseUrl()).contains("1234567890").contains("cn-beijing");
    }

    @Test
    void providesConciseEngineSpecificEnvironmentGuidesWithoutOverfitting() {
        WebAgentProperties dockerProps = new WebAgentProperties();
        SandboxProviderExecutor dockerExecutor = createExecutor(dockerProps);
        String dockerGuide = dockerExecutor.resolveEnvironmentGuide();
        assertThat(dockerGuide)
                .contains("<sandbox_environment>")
                .contains("/workspace")
                .contains("agent-browser")
                .contains("none")
                .doesNotContain("browsertool");

        WebAgentProperties agentRunProps = new WebAgentProperties();
        agentRunProps.getSandbox().setProvider("agentrun");
        agentRunProps.getSandbox().setExecTimeoutSeconds(240);
        agentRunProps.getSandbox().getAgentrun().setApiKey("ak-test");
        agentRunProps.getSandbox().getAgentrun().setAccountId("12345");
        agentRunProps.getSandbox().getAgentrun().setTemplateName("tpl");
        agentRunProps.getSandbox().getAgentrun().setMcpServerUrl("https://mcp.example.com");

        SandboxProviderExecutor agentRunExecutor = createExecutor(agentRunProps);
        AgentRunSandboxClientOptions options =
                (AgentRunSandboxClientOptions) agentRunExecutor.resolveSpec().toSandboxContext().getClientOptions();
        assertThat(options.getReadTimeoutSeconds()).isEqualTo(240);

        String agentRunGuide = agentRunExecutor.resolveEnvironmentGuide();
        assertThat(agentRunGuide)
                .contains("<sandbox_environment>")
                .contains("/tmp/workspace")
                .contains("--cdp 9222")
                .contains("30 秒")
                .contains("--disable-dev-shm-usage")
                .contains("web_fetch")
                .doesNotContain("browsertool");
    }

    @Test
    void agentRunAcceptsExplicitDataPlaneBaseUrlWithoutAccountId() {
        WebAgentProperties props = new WebAgentProperties();
        props.getSandbox().setProvider("AGENTRUN");
        props.getSandbox().getAgentrun().setApiKey("ak-test");
        props.getSandbox().getAgentrun().setTemplateName("tpl");
        props.getSandbox().getAgentrun().setMcpServerUrl("https://mcp.example.com");
        props.getSandbox().getAgentrun().setDataPlaneBaseUrl("https://custom-dataplane.example.com/");

        SandboxProviderExecutor executor = createExecutor(props);
        AgentRunSandboxClientOptions options =
                (AgentRunSandboxClientOptions) executor.resolveSpec().toSandboxContext().getClientOptions();
        assertThat(options.getResolvedDataPlaneBaseUrl()).isEqualTo("https://custom-dataplane.example.com");
    }

    @Test
    void failsFastInConstructorWhenAgentRunConfigMissingOrProviderUnknown() {
        WebAgentProperties missingApiKey = new WebAgentProperties();
        missingApiKey.getSandbox().setProvider("agentrun");
        assertThatThrownBy(() -> createExecutor(missingApiKey))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("API key");

        WebAgentProperties missingMcpUrl = new WebAgentProperties();
        missingMcpUrl.getSandbox().setProvider("agentrun");
        missingMcpUrl.getSandbox().getAgentrun().setApiKey("ak-test");
        missingMcpUrl.getSandbox().getAgentrun().setAccountId("12345");
        missingMcpUrl.getSandbox().getAgentrun().setTemplateName("tpl");
        assertThatThrownBy(() -> createExecutor(missingMcpUrl))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("MCP server URL");

        WebAgentProperties missingEndpoint = new WebAgentProperties();
        missingEndpoint.getSandbox().setProvider("agentrun");
        missingEndpoint.getSandbox().getAgentrun().setApiKey("ak-test");
        missingEndpoint.getSandbox().getAgentrun().setTemplateName("tpl");
        missingEndpoint.getSandbox().getAgentrun().setMcpServerUrl("https://mcp.example.com");
        assertThatThrownBy(() -> createExecutor(missingEndpoint))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("accountId");

        WebAgentProperties invalidProvider = new WebAgentProperties();
        invalidProvider.getSandbox().setProvider("k8s");
        assertThatThrownBy(() -> createExecutor(invalidProvider))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("webagent.sandbox.provider");
    }

    @Test
    void respectsExplicitWorkspaceRootForBothDockerAndAgentRun() {
        WebAgentProperties props = new WebAgentProperties();
        props.getSandbox().setProvider("agentrun");
        props.getSandbox().setWorkspaceRoot("/mnt/nas/workspace");
        props.getSandbox().getAgentrun().setApiKey("ak-test");
        props.getSandbox().getAgentrun().setAccountId("12345");
        props.getSandbox().getAgentrun().setTemplateName("tpl");
        props.getSandbox().getAgentrun().setMcpServerUrl("https://mcp.example.com");

        SandboxProviderExecutor executor = createExecutor(props);
        AgentRunSandboxClientOptions options =
                (AgentRunSandboxClientOptions) executor.resolveSpec().toSandboxContext().getClientOptions();
        assertThat(options.getWorkspaceRoot()).isEqualTo("/mnt/nas/workspace");
    }
}
