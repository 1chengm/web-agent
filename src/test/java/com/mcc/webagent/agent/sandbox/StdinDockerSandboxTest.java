package com.mcc.webagent.agent.sandbox;

import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.strategy.sandbox.DockerSandboxStrategy;
import com.mcc.webagent.strategy.sandbox.SandboxProviderExecutor;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxState;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link StdinDockerSandbox} 与 {@link StdinDockerSandboxClient} 单元测试：
 * 验证路径安全校验、父目录解析、客户端实例包装及 {@link DockerSandboxStrategy} 注入装配。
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
    void dockerStrategyWiresStdinDockerSandboxClient() {
        WebAgentProperties props = new WebAgentProperties();
        SandboxProviderExecutor executor = new SandboxProviderExecutor(
                props, null, List.of(new DockerSandboxStrategy(props)));

        SandboxContext context = executor.resolveSpec().toSandboxContext();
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
    void persistTarCommandAlwaysExcludesBuildArtifactsAndNodeModules() {
        WorkspaceSpec wsSpec = new WorkspaceSpec();
        wsSpec.setRoot("/workspace");

        List<String> argv = StdinDockerSandbox.buildPersistTarCommand("cid-123", "/workspace", wsSpec);

        assertThat(argv).startsWith("docker", "exec", "cid-123", "tar");
        assertThat(argv).contains(
                "--exclude=./node_modules",
                "--exclude=node_modules",
                "--exclude=./dist",
                "--exclude=dist",
                "--exclude=./.git",
                "--exclude=.git",
                "--exclude=./.pnpm-store",
                "--exclude=.pnpm-store",
                "--exclude=./.vite",
                "--exclude=.vite",
                "--exclude=./.skills-cache",
                "--exclude=.skills-cache",
                "--exclude=./uploads",
                "--exclude=uploads",
                "--exclude=./__pycache__",
                "--exclude=__pycache__",
                "--exclude=./.venv",
                "--exclude=.venv");
        assertThat(argv.subList(argv.size() - 5, argv.size()))
                .containsExactly("-cf", "-", "-C", "/workspace", ".");
    }

    @Test
    void boundedSnapshotStreamEnforcesSizeLimit() throws Exception {
        byte[] okPayload = new byte[1024];
        byte[] read = StdinDockerSandbox.readBoundedSnapshotStream(new ByteArrayInputStream(okPayload), 2048);
        assertThat(read).hasSize(1024);

        byte[] oversized = new byte[4096];
        assertThatThrownBy(() -> StdinDockerSandbox.readBoundedSnapshotStream(
                new ByteArrayInputStream(oversized), 1024))
                .isInstanceOf(StdinDockerSandbox.SnapshotSizeExceededException.class)
                .hasMessageContaining("1024");
    }

    @Test
    void buildBatchTarBytesWithModesPreservesExecutablePermissions() throws Exception {
        DockerSandboxState state = new DockerSandboxState();
        state.setWorkspaceRoot("/workspace");
        WorkspaceSpec wsSpec = new WorkspaceSpec();
        wsSpec.setRoot("/workspace");
        state.setWorkspaceSpec(wsSpec);
        StdinDockerSandbox sandbox = new StdinDockerSandbox(state);

        byte[] tarBytes = sandbox.buildBatchTarBytesWithModes(List.of(
                new StdinDockerSandbox.UploadEntry(".skills-cache/global/pg/demo/scripts/run.sh",
                        "#!/bin/sh\necho ok\n".getBytes(StandardCharsets.UTF_8),
                        StdinDockerSandbox.TAR_EXECUTABLE_MODE),
                new StdinDockerSandbox.UploadEntry("uploads/data.csv",
                        "a,b\n1,2\n".getBytes(StandardCharsets.UTF_8),
                        0644)));

        Map<String, Integer> modes = new LinkedHashMap<>();
        try (TarArchiveInputStream tis = new TarArchiveInputStream(new ByteArrayInputStream(tarBytes))) {
            TarArchiveEntry entry;
            while ((entry = tis.getNextEntry()) != null) {
                modes.put(entry.getName(), entry.getMode() & 0777);
            }
        }
        assertThat(modes).containsEntry(".skills-cache/global/pg/demo/scripts/run.sh", 0755);
        assertThat(modes).containsEntry("uploads/data.csv", 0644);
    }

    @Test
    void batchTarBuilderPacksMultipleFilesWithSafeRelativePaths() throws Exception {
        DockerSandboxState state = new DockerSandboxState();
        state.setWorkspaceRoot("/workspace");
        WorkspaceSpec wsSpec = new WorkspaceSpec();
        wsSpec.setRoot("/workspace");
        state.setWorkspaceSpec(wsSpec);
        StdinDockerSandbox sandbox = new StdinDockerSandbox(state);

        byte[] tarBytes = sandbox.buildBatchTarBytes(List.of(
                Map.entry("src/data/三角函数.ts", "export const title = '三角函数专题';".getBytes(StandardCharsets.UTF_8)),
                Map.entry("/workspace/src/views/HomeView.vue", "<template><h1>主页</h1></template>".getBytes(StandardCharsets.UTF_8))));

        Map<String, String> unpacked = new LinkedHashMap<>();
        try (TarArchiveInputStream tis = new TarArchiveInputStream(new ByteArrayInputStream(tarBytes), StandardCharsets.UTF_8.name())) {
            TarArchiveEntry entry;
            while ((entry = tis.getNextEntry()) != null) {
                unpacked.put(entry.getName(), new String(tis.readAllBytes(), StandardCharsets.UTF_8));
            }
        }

        assertThat(unpacked)
                .containsEntry("src/data/三角函数.ts", "export const title = '三角函数专题';")
                .containsEntry("src/views/HomeView.vue", "<template><h1>主页</h1></template>");

        assertThatThrownBy(() -> sandbox.buildBatchTarBytes(List.of(
                Map.entry("../escape.txt", "boom".getBytes(StandardCharsets.UTF_8)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("escapes workspace root");
    }
}
