package com.mcc.webagent.agent.sandbox;

import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxClient;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxClientOptions;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxClient;
import io.agentscope.harness.agent.sandbox.SandboxState;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;

/**
 * 装饰官方 {@link AgentRunSandboxClient}，在 {@code create} / {@code resume} 返回时自动包装为
 * {@link BoundedAgentRunSandbox}（对齐 {@link StdinDockerSandboxClient}）。
 *
 * @author web-agent
 * @since 2026-12-22
 */
public class BoundedAgentRunSandboxClient implements SandboxClient<AgentRunSandboxClientOptions> {

    private final AgentRunSandboxClient delegate;

    public BoundedAgentRunSandboxClient(AgentRunSandboxClientOptions defaultOptions) {
        this.delegate = new AgentRunSandboxClient(defaultOptions, null);
    }

    @Override
    public Sandbox create(
            WorkspaceSpec workspaceSpec,
            SandboxSnapshotSpec snapshotSpec,
            AgentRunSandboxClientOptions options) {
        return new BoundedAgentRunSandbox(delegate.create(workspaceSpec, snapshotSpec, options));
    }

    @Override
    public Sandbox resume(SandboxState state) {
        return new BoundedAgentRunSandbox(delegate.resume(state));
    }

    @Override
    public void delete(Sandbox sandbox) {
        delegate.delete(sandbox);
    }

    @Override
    public String serializeState(SandboxState state) {
        return delegate.serializeState(state);
    }

    @Override
    public SandboxState deserializeState(String serialized) {
        return delegate.deserializeState(serialized);
    }

    @Override
    public SandboxState deserializeState(String serialized, SandboxSnapshotSpec snapshotSpec) {
        return delegate.deserializeState(serialized, snapshotSpec);
    }
}
