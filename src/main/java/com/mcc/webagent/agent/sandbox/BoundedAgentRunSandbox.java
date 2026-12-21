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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.zip.GZIPOutputStream;

/**
 * AgentRun 沙箱装饰器（对齐 {@link StdinDockerSandbox}），补齐 AgentScope 2.0.5 官方 {@code AgentRunSandbox} 三项缺口：
 * <ol>
 *   <li>分片二进制 {@link SandboxFileTransfer}（下载 256KB/片防 512KB stdout 截断；上传 48KB/片提速）；</li>
 *   <li>{@link #persistWorkspace()} 应用 {@link SandboxArchivePolicy} 排除依赖与 16MB 熔断，输出标准未压缩 tar 以兼容原生 stdin {@code tar xf -} 恢复；</li>
 *   <li>{@link #start()} 首次 Skill 投影改用 gzip + 48KB 分片直传，将官方 4KB 串行投影从 ~80s 压至 ~2s。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Slf4j
public class BoundedAgentRunSandbox implements Sandbox, SandboxFileTransfer {

    static final int DOWNLOAD_CHUNK_BYTES = 256 * 1024;
    static final int UPLOAD_CHUNK_BYTES = 48 * 1024;
    static final int MAX_DOWNLOAD_BYTES = 64 * 1024 * 1024;

    private static final int TRANSFER_TIMEOUT_SECONDS = 120;
    private static final int PERSIST_TAR_TIMEOUT_SECONDS = 180;
    private static final String TMP_SNAPSHOT_TAR = "/tmp/.wa-ws-snapshot.tar";
    private static final String TMP_PROJECTION_TAR_GZ = "/tmp/.wa-proj.tar.gz";
    private static final String TMP_HYDRATE_ARCHIVE = "/tmp/.wa-hydrate.tar";

    private static final String PYTHON_READ_CHUNK_SCRIPT = """
            import base64, os, sys
            p, off, ln = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
            if not os.path.isfile(p):
                sys.stderr.write('NOT_FOUND:' + p); sys.exit(2)
            sz = os.path.getsize(p)
            with open(p, 'rb') as f:
                f.seek(off); data = f.read(ln)
            eof = 1 if off + len(data) >= sz else 0
            sys.stdout.write(f'{sz}:{eof}:' + base64.b64encode(data).decode('ascii'))
            """;

    private static final String PYTHON_WRITE_CHUNK_SCRIPT = """
            import base64, os, sys
            p, mode, payload = sys.argv[1], sys.argv[2], sys.argv[3]
            parent = os.path.dirname(p)
            if parent:
                os.makedirs(parent, exist_ok=True)
            with open(p, mode) as f:
                if payload:
                    f.write(base64.b64decode(payload))
            """;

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
            byte[] gzBytes = gzip(projection.tarBytes());
            extractArchiveToWorkspace(gzBytes, TMP_PROJECTION_TAR_GZ, "-xzf",
                    TRANSFER_TIMEOUT_SECONDS, SandboxErrorCode.WORKSPACE_START_ERROR);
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
            long size = parseLastLineLong(tarRes.stdout());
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
            removeQuietly(TMP_SNAPSHOT_TAR);
        }
    }

    @Override
    public void hydrateWorkspace(InputStream archive) throws Exception {
        byte[] raw = archive != null ? archive.readAllBytes() : new byte[0];
        if (raw.length > 0) {
            extractArchiveToWorkspace(raw, TMP_HYDRATE_ARCHIVE, "-xf",
                    PERSIST_TAR_TIMEOUT_SECONDS, SandboxErrorCode.WORKSPACE_ARCHIVE_READ_ERROR);
        }
    }

    @Override
    public boolean supportsFileTransfer(String remotePath) {
        return remotePath != null && !remotePath.isBlank();
    }

    @Override
    public void uploadFile(String remotePath, byte[] content) throws Exception {
        if (content == null) {
            throw new IllegalArgumentException("File content must not be null");
        }
        String target = resolveRemotePath(remotePath);
        if (content.length == 0) {
            execWriteChunk(target, "wb", "");
            return;
        }
        Base64.Encoder encoder = Base64.getEncoder();
        for (int offset = 0; offset < content.length; offset += UPLOAD_CHUNK_BYTES) {
            int len = Math.min(UPLOAD_CHUNK_BYTES, content.length - offset);
            byte[] slice = (offset == 0 && len == content.length)
                    ? content
                    : Arrays.copyOfRange(content, offset, offset + len);
            execWriteChunk(target, offset == 0 ? "wb" : "ab", encoder.encodeToString(slice));
        }
    }

    @Override
    public byte[] downloadFile(String remotePath) throws Exception {
        String target = resolveRemotePath(remotePath);
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        Base64.Decoder decoder = Base64.getDecoder();
        long offset = 0;
        while (true) {
            String cmd = "python3 -c " + SandboxArchivePolicy.shellSingleQuote(PYTHON_READ_CHUNK_SCRIPT)
                    + " " + SandboxArchivePolicy.shellSingleQuote(target)
                    + " " + offset + " " + DOWNLOAD_CHUNK_BYTES;
            ExecResult res = delegate.exec(null, cmd, TRANSFER_TIMEOUT_SECONDS);
            if (!res.ok()) {
                throw new IOException("AgentRun file download failed for " + target + ": " + res.combinedOutput());
            }
            String payload = res.stdout() != null ? res.stdout().trim() : "";
            int c1 = payload.indexOf(':');
            int c2 = c1 >= 0 ? payload.indexOf(':', c1 + 1) : -1;
            if (c1 < 0 || c2 < 0) {
                throw new IOException("Malformed chunk header while downloading " + target);
            }
            long totalSize = Long.parseLong(payload.substring(0, c1));
            if (totalSize > MAX_DOWNLOAD_BYTES) {
                throw new IOException("File exceeds AgentRun download limit (" + MAX_DOWNLOAD_BYTES
                        + " bytes): " + target + " (" + totalSize + " bytes)");
            }
            boolean eof = "1".equals(payload.substring(c1 + 1, c2));
            String b64 = payload.substring(c2 + 1);
            if (!b64.isEmpty()) {
                byte[] decoded = decoder.decode(b64);
                out.write(decoded);
                offset += decoded.length;
            }
            if (eof || b64.isEmpty()) {
                break;
            }
        }
        return out.toByteArray();
    }

    /**
     * 构造带依赖排除项的标准未压缩 tar 打包命令（未压缩 tar 确保 AgentScope 原生 stdin {@code tar xf -} 与 Docker 引擎完全互通）。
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

    private void extractArchiveToWorkspace(
            byte[] archiveBytes, String tmpArchivePath, String tarExtractFlags,
            int timeoutSeconds, SandboxErrorCode errorCode) throws Exception {
        String workspaceRoot = resolveWorkspaceRoot();
        uploadFile(tmpArchivePath, archiveBytes);
        try {
            String cmd = "set -e\nmkdir -p " + SandboxArchivePolicy.shellSingleQuote(workspaceRoot)
                    + "\ntar " + tarExtractFlags + " " + tmpArchivePath
                    + " -C " + SandboxArchivePolicy.shellSingleQuote(workspaceRoot);
            ExecResult res = delegate.exec(null, cmd, timeoutSeconds);
            if (!res.ok()) {
                throw new SandboxException.SandboxRuntimeException(
                        errorCode, "AgentRun archive extract failed: " + res.combinedOutput());
            }
        } finally {
            removeQuietly(tmpArchivePath);
        }
    }

    private void execWriteChunk(String target, String mode, String base64Payload) throws Exception {
        String cmd = "python3 -c " + SandboxArchivePolicy.shellSingleQuote(PYTHON_WRITE_CHUNK_SCRIPT)
                + " " + SandboxArchivePolicy.shellSingleQuote(target)
                + " " + SandboxArchivePolicy.shellSingleQuote(mode)
                + " " + SandboxArchivePolicy.shellSingleQuote(base64Payload);
        ExecResult res = delegate.exec(null, cmd, TRANSFER_TIMEOUT_SECONDS);
        if (!res.ok()) {
            throw new IOException("AgentRun file upload failed for " + target + ": " + res.combinedOutput());
        }
    }

    private void removeQuietly(String remotePath) {
        try {
            delegate.exec(null, "rm -f " + remotePath, 15);
        } catch (Exception ignored) {
            // 临时归档清理失败不影响主流程
        }
    }

    private String resolveRemotePath(String remotePath) {
        if (remotePath == null || remotePath.isBlank()) {
            throw new IllegalArgumentException("Remote path must not be blank");
        }
        String unix = remotePath.trim().replace('\\', '/');
        String candidate = unix.startsWith("/") ? unix : resolveWorkspaceRoot() + "/" + unix;
        String normalized = Path.of(candidate).normalize().toString().replace('\\', '/');
        return normalized.startsWith("/") ? normalized : "/" + normalized;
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

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, raw.length / 4));
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        }
        return out.toByteArray();
    }

    private static long parseLastLineLong(String stdout) {
        if (stdout == null || stdout.isBlank()) {
            return 0L;
        }
        String[] lines = stdout.trim().split("\\R");
        return Long.parseLong(lines[lines.length - 1].trim());
    }
}
