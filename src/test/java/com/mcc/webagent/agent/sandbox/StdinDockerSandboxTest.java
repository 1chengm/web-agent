package com.mcc.webagent.agent.sandbox;

import com.mcc.webagent.common.enums.SandboxProfileEnum;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxState;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link StdinDockerSandbox} 与 {@link StdinDockerSandboxClient} 单元测试：
 * 验证路径安全校验、父目录解析、客户端实例包装及 {@link SandboxSpecFactory} 注入装配。
 *
 * @author web-agent
 * @since 2026-11-25
 */
class StdinDockerSandboxTest {

    @Test
    void clientCreatesAndResumesStdinDockerSandbox() {
        StdinDockerSandboxClient client = new StdinDockerSandboxClient();
        DockerSandboxClientOptions options = new DockerSandboxClientOptions()
                .image("webagent/builder:node20")
                .workspaceRoot("/workspace");

        WorkspaceSpec wsSpec = new WorkspaceSpec();
        wsSpec.setRoot("/workspace");
        Sandbox created = client.create(wsSpec, null, options);
        assertThat(created).isInstanceOf(StdinDockerSandbox.class);
        assertThat(created.getState()).isInstanceOf(DockerSandboxState.class);

        Sandbox resumed = client.resume(created.getState());
        assertThat(resumed).isInstanceOf(StdinDockerSandbox.class);
    }

    @Test
    void specFactoryWiresStdinDockerSandboxClient() {
        WebAgentProperties.Sandbox sandboxProps = new WebAgentProperties.Sandbox();
        SandboxSpecFactory factory = new SandboxSpecFactory(sandboxProps, null);

        SandboxContext context = factory.createSandboxContext(SandboxProfileEnum.WEB_APP);
        assertThat(context.getClient()).isInstanceOf(StdinDockerSandboxClient.class);
    }

    @Test
    void validatesUploadPathsWithinWorkspaceRoot() {
        DockerSandboxState state = new DockerSandboxState();
        state.setWorkspaceRoot("/workspace");
        WorkspaceSpec wsSpec = new WorkspaceSpec();
        wsSpec.setRoot("/workspace");
        state.setWorkspaceSpec(wsSpec);
        StdinDockerSandbox sandbox = new StdinDockerSandbox(state);

        assertThat(sandbox.validateAndResolveUploadPath("src/views/HomeView.vue"))
                .isEqualTo("/workspace/src/views/HomeView.vue");
        assertThat(sandbox.validateAndResolveUploadPath("/workspace/index.html"))
                .isEqualTo("/workspace/index.html");
        assertThat(sandbox.validateAndResolveUploadPath("src\\data\\portfolio.ts"))
                .isEqualTo("/workspace/src/data/portfolio.ts");

        // 越界、路径穿越、空路径与指向工作区根目录自身必须拦截
        assertThatThrownBy(() -> sandbox.validateAndResolveUploadPath("/tmp/evil.py"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("escapes workspace root");
        assertThatThrownBy(() -> sandbox.validateAndResolveUploadPath("../etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("escapes workspace root");
        assertThatThrownBy(() -> sandbox.validateAndResolveUploadPath("/workspace"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sandbox.validateAndResolveUploadPath("   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void extractsParentDirectoryCorrectly() {
        assertThat(StdinDockerSandbox.extractParentDir("/workspace/src/views/HomeView.vue"))
                .isEqualTo("/workspace/src/views");
        assertThat(StdinDockerSandbox.extractParentDir("/workspace/index.html"))
                .isEqualTo("/workspace");
        assertThat(StdinDockerSandbox.extractParentDir("/index.html"))
                .isEqualTo("/");
    }
}
