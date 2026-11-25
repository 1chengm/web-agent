package com.mcc.webagent.agent.sandbox;

import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxState;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClient;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxState;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;

/**
 * 自定义 Docker 沙箱客户端：复用官方 {@link DockerSandboxClient} 的状态构造与序列化逻辑，
 * 仅将创建的沙箱实例替换为 {@link StdinDockerSandbox}，以在全平台（尤其 Windows 宿主机）
 * 下安全透传命令脚本与二进制文件，同时避免 {@code docker cp} 造成的 {@code root:root} 权限问题。
 *
 * @author web-agent
 * @since 2026-11-25
 */
public class StdinDockerSandboxClient extends DockerSandboxClient {

    @Override
    public Sandbox create(
            WorkspaceSpec workspaceSpec,
            SandboxSnapshotSpec snapshotSpec,
            DockerSandboxClientOptions options) {
        Sandbox base = super.create(workspaceSpec, snapshotSpec, options);
        return wrapWithStdinSandbox(base.getState());
    }

    @Override
    public Sandbox resume(SandboxState state) {
        Sandbox base = super.resume(state);
        return wrapWithStdinSandbox(base.getState());
    }

    private static Sandbox wrapWithStdinSandbox(SandboxState state) {
        if (state instanceof DockerSandboxState dockerState) {
            return new StdinDockerSandbox(dockerState);
        }
        throw new IllegalArgumentException(
                "期望 DockerSandboxState，实际收到: " + (state != null ? state.getClass().getName() : "null"));
    }
}
