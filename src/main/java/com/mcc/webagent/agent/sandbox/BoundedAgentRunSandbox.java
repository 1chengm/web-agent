package com.mcc.webagent.agent.sandbox;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxState;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxErrorCode;
import io.agentscope.harness.agent.sandbox.SandboxException;
import io.agentscope.harness.agent.sandbox.SandboxFileTransfer;
import io.agentscope.harness.agent.sandbox.SandboxState;
import io.agentscope.harness.agent.sandbox.WorkspaceMountSupport;
import io.agentscope.harness.agent.sandbox.WorkspaceProjectionApplier;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshot;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Objects;

/**
 * AgentRun 沙箱轻量生命周期装饰器（对齐 {@link StdinDockerSandbox}）：
 * 专注托管高速 gzip Skill 投影、{@link SandboxArchivePolicy} 有界未压缩 tar 快照与未启动 {@code stop()} 保护；
 * 底层二进制文件传输委托给 {@link AgentRunTransferSupport}。
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Slf4j
public class BoundedAgentRunSandbox implements Sandbox, SandboxFileTransfer {

    static final int DOWNLOAD_CHUNK_BYTES = AgentRunTransferSupport.DOWNLOAD_CHUNK_BYTES;
    static final int UPLOAD_CHUNK_BYTES = AgentRunTransferSupport.UPLOAD_CHUNK_BYTES;

    private static final int PERSIST_TAR_TIMEOUT_SECONDS = 180;
    private static final String TMP_SNAPSHOT_TAR = "/tmp/.wa-ws-snapshot.tar";
    private static final String TMP_PROJECTION_TAR_GZ = "/tmp/.wa-proj.tar.gz";
    private static final String TMP_HYDRATE_ARCHIVE = "/tmp/.wa-hydrate.tar";

    private final Sandbox delegate;

    public BoundedAgentRunSandbox(Sandbox delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate sandbox must not be null");
    }

    @Override
    public void start() throws Exception {
        SandboxState state = delegate.getState();
        WorkspaceSpec wsSpec = state != null ? state.getWorkspaceSpec() : null;
        WorkspaceProjectionApplier.ProjectionPayload projection =
                wsSpec != null ? WorkspaceProjectionApplier.build(wsSpec) : null;
        if (projection == null || projection.fileCount() <= 0
                || Objects.equals(projection.hash(), state.getWorkspaceProjectionHash())) {
            delegate.start();
            return;
        }

        String previousHash = state.getWorkspaceProjectionHash();
        state.setWorkspaceProjectionHash(projection.hash());
        try {
            delegate.start();
            byte[] gzBytes = AgentRunTransferSupport.gzip(projection.tarBytes());
            AgentRunTransferSupport.extractArchiveToWorkspace(
                    delegate, resolveWorkspaceRoot(), gzBytes, TMP_PROJECTION_TAR_GZ, "-xzf",
                    AgentRunTransferSupport.TRANSFER_TIMEOUT_SECONDS, SandboxErrorCode.WORKSPACE_START_ERROR);
            log.info("[sandbox-agentrun] 高速投影完成：files={}, rawBytes={}, gzipBytes={}, root={}",
                    projection.fileCount(), projection.tarBytes().length, gzBytes.length, resolveWorkspaceRoot());
        } catch (Exception e) {
            state.setWorkspaceProjectionHash(previousHash);
            throw e;
        }
    }

    @Override
    public void stop() throws Exception {
        if (!delegate.isRunning()) {
            return;
        }
        SandboxState state = delegate.getState();
        SandboxSnapshot snapshot = state != null ? state.getSnapshot() : null;
        if (snapshot != null && snapshot.isPersistenceEnabled()) {
            try (InputStream archive = persistWorkspace()) {
                snapshot.persist(archive);
            }
            state.setSnapshot(null);
            try {
                delegate.stop();
            } finally {
                state.setSnapshot(snapshot);
            }
            return;
        }
        delegate.stop();
    }

    @Override
    public void shutdown() throws Exception {
        delegate.shutdown();
    }

    @Override
    public void close() throws Exception {
        try {
            stop();
        } catch (Exception e) {
            log.warn("[sandbox-agentrun] Failed to stop sandbox during close, continuing shutdown", e);
        }
        shutdown();
    }

    @Override
    public boolean isRunning() {
        return delegate.isRunning();
    }

    @Override
    public SandboxState getState() {
        return delegate.getState();
    }

    @Override
    public ExecResult exec(RuntimeContext ctx, String command, Integer timeoutSeconds) throws Exception {
        return delegate.exec(ctx, command, timeoutSeconds);
    }

    @Override
    public InputStream persistWorkspace() throws Exception {
        SandboxState state = delegate.getState();
        if (state instanceof AgentRunSandboxState arState && arState.isWorkspaceOnNas()) {
            return InputStream.nullInputStream();
        }
        String tarCmd = buildBoundedPersistTarCommand(resolveWorkspaceRoot(), state != null ? state.getWorkspaceSpec() : null);
        try {
            ExecResult tarRes = delegate.exec(null, tarCmd, PERSIST_TAR_TIMEOUT_SECONDS);
            if (!tarRes.ok()) {
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_ARCHIVE_WRITE_ERROR,
                        "AgentRun workspace snapshot tar failed: " + tarRes.combinedOutput());
            }
            long size = AgentRunTransferSupport.parseLastLineLong(tarRes.stdout());
            if (size > SandboxArchivePolicy.MAX_SNAPSHOT_BYTES) {
                log.warn("AgentRun 工作区快照超过安全上限 ({} > {} bytes)，已熔断中止",
                        size, SandboxArchivePolicy.MAX_SNAPSHOT_BYTES);
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_ARCHIVE_WRITE_ERROR,
                        "Workspace snapshot exceeded safety limit of "
                                + SandboxArchivePolicy.MAX_SNAPSHOT_BYTES + " bytes (actual=" + size + ")");
            }
            return size == 0 ? InputStream.nullInputStream() : new ByteArrayInputStream(downloadFile(TMP_SNAPSHOT_TAR));
        } finally {
            AgentRunTransferSupport.removeQuietly(delegate, TMP_SNAPSHOT_TAR);
        }
    }

    @Override
    public void hydrateWorkspace(InputStream archive) throws Exception {
        byte[] raw = archive != null ? archive.readAllBytes() : new byte[0];
        if (raw.length > 0) {
            AgentRunTransferSupport.extractArchiveToWorkspace(
                    delegate, resolveWorkspaceRoot(), raw, TMP_HYDRATE_ARCHIVE, "-xf",
                    PERSIST_TAR_TIMEOUT_SECONDS, SandboxErrorCode.WORKSPACE_ARCHIVE_READ_ERROR);
        }
    }

    @Override
    public boolean supportsFileTransfer(String remotePath) {
        return remotePath != null && !remotePath.isBlank();
    }

    @Override
    public void uploadFile(String remotePath, byte[] content) throws Exception {
        AgentRunTransferSupport.uploadFile(delegate, resolveWorkspaceRoot(), remotePath, content);
    }

    @Override
    public byte[] downloadFile(String remotePath) throws Exception {
        return AgentRunTransferSupport.downloadFile(delegate, resolveWorkspaceRoot(), remotePath);
    }

    /**
     * 构造带依赖排除项的标准未压缩 tar 打包命令（与 Docker 引擎及 AgentScope 原生 stdin {@code tar xf -} 完全互通）。
     */
    static String buildBoundedPersistTarCommand(String workspaceRoot, WorkspaceSpec workspaceSpec) {
        StringBuilder sb = new StringBuilder(384);
        sb.append("set -e\nrm -f ").append(TMP_SNAPSHOT_TAR).append("\ntar");
        if (workspaceSpec != null) {
            for (String arg : WorkspaceMountSupport.tarExcludeArgsForBindMounts(workspaceSpec)) {
                sb.append(' ').append(SandboxArchivePolicy.shellSingleQuote(arg));
            }
        }
        sb.append(SandboxArchivePolicy.buildTarExcludeFlags(false))
                .append(" -cf ").append(TMP_SNAPSHOT_TAR)
                .append(" -C ").append(SandboxArchivePolicy.shellSingleQuote(workspaceRoot))
                .append(" .\nstat -c %s ").append(TMP_SNAPSHOT_TAR);
        return sb.toString();
    }

    private String resolveWorkspaceRoot() {
        SandboxState state = delegate.getState();
        if (state instanceof AgentRunSandboxState ar && ar.getWorkspaceRoot() != null && !ar.getWorkspaceRoot().isBlank()) {
            return ar.getWorkspaceRoot();
        }
        if (state != null && state.getWorkspaceSpec() != null && state.getWorkspaceSpec().getRoot() != null) {
            return state.getWorkspaceSpec().getRoot();
        }
        return "/tmp/workspace";
    }
}
