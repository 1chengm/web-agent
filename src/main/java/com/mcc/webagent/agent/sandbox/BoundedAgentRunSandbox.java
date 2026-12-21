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
import java.util.Base64;
import java.util.Objects;
import java.util.zip.GZIPOutputStream;

/**
 * AgentRun 沙箱装饰器（与 {@link StdinDockerSandbox} 体验完全对齐），补齐官方 {@code AgentRunSandbox} 两项核心缺口：
 * <ol>
 *   <li>实现 {@link SandboxFileTransfer} 分片二进制收发（下载每片 256KB 原始字节，base64 约 349KB，严格低于 MCP {@code doExec} 的 512KB 截断线；
 *       上传每片 48KB 原始字节直写目标路径），确保 {@code dist.tar.gz}、PDF/XLSX/PNG 等大文件与用户附件收发无截断且提速 10 倍以上；</li>
 *   <li>覆写 {@link #persistWorkspace()} 与 {@link #stop()}，在快照打包 {@code tar} 命令中强制复用 {@link StdinDockerSandbox#SNAPSHOT_EXCLUDES}
 *       排除 {@code node_modules / dist / uploads / .skills-cache / .git}，并校验 {@value StdinDockerSandbox#MAX_PERSIST_SNAPSHOT_BYTES} 字节硬上限，
 *       彻底避免 Vue 工程快照把百 MB 依赖写入 PostgreSQL 或触发数万次 MCP 分片请求。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Slf4j
public class BoundedAgentRunSandbox implements Sandbox, SandboxFileTransfer {

    /** 单次分片下载的原始字节数（256KB -> Base64 约 349KB，留足余量低于官方 512KB stdout 截断上限）。 */
    static final int DOWNLOAD_CHUNK_BYTES = 256 * 1024;

    /** 单次分片上传的原始字节数（48KB -> Base64 约 64KB，避免命令行过长并较官方 4KB 分片减少 16 倍往返）。 */
    static final int UPLOAD_CHUNK_BYTES = 48 * 1024;

    /** 单文件下载硬上限（64MB），保护 JVM 堆内存。 */
    static final int MAX_DOWNLOAD_BYTES = 64 * 1024 * 1024;

    private static final int TRANSFER_TIMEOUT_SECONDS = 120;
    private static final int PERSIST_TAR_TIMEOUT_SECONDS = 180;
    private static final String DEFAULT_WORKSPACE_ROOT = "/tmp/workspace";
    private static final String TMP_SNAPSHOT_TAR = "/tmp/.wa-ws-snapshot.tar.gz";
    private static final String TMP_PROJECTION_TAR_GZ = "/tmp/.wa-proj.tar.gz";
    private static final String TMP_HYDRATE_ARCHIVE = "/tmp/.wa-hydrate.tar";

    private static final String PYTHON_READ_CHUNK_SCRIPT =
            "import base64, os, sys\n"
                    + "p, off, ln = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])\n"
                    + "if not os.path.isfile(p):\n"
                    + "    sys.stderr.write('NOT_FOUND:' + p)\n"
                    + "    sys.exit(2)\n"
                    + "sz = os.path.getsize(p)\n"
                    + "with open(p, 'rb') as f:\n"
                    + "    f.seek(off)\n"
                    + "    data = f.read(ln)\n"
                    + "eof = 1 if off + len(data) >= sz else 0\n"
                    + "sys.stdout.write(f'{sz}:{eof}:' + base64.b64encode(data).decode('ascii'))\n";

    private static final String PYTHON_WRITE_CHUNK_SCRIPT =
            "import base64, os, sys\n"
                    + "p, mode, payload = sys.argv[1], sys.argv[2], sys.argv[3]\n"
                    + "parent = os.path.dirname(p)\n"
                    + "if parent:\n"
                    + "    os.makedirs(parent, exist_ok=True)\n"
                    + "with open(p, mode) as f:\n"
                    + "    if payload:\n"
                    + "        f.write(base64.b64decode(payload))\n";

    private final Sandbox delegate;

    public BoundedAgentRunSandbox(Sandbox delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate sandbox must not be null");
    }

    @Override
    public void start() throws Exception {
        SandboxState state = delegate.getState();
        WorkspaceSpec wsSpec = state != null ? state.getWorkspaceSpec() : null;
        WorkspaceProjectionApplier.ProjectionPayload pendingProjection =
                wsSpec != null ? WorkspaceProjectionApplier.build(wsSpec) : null;
        boolean interceptProjection = pendingProjection != null
                && pendingProjection.fileCount() > 0
                && !Objects.equals(pendingProjection.hash(), state.getWorkspaceProjectionHash());

        if (!interceptProjection) {
            delegate.start();
            return;
        }

        String previousHash = state.getWorkspaceProjectionHash();
        // 预先写入投影哈希，跳过官方 AbstractBaseSandbox 内 4KB/片未压缩慢速投影；
        // 待 delegate.start() 建好工作区后，改用 gzip + 48KB/片高速投影（耗时从 ~80s 降至 ~2s）。
        state.setWorkspaceProjectionHash(pendingProjection.hash());
        try {
            delegate.start();
            applyFastGzipProjection(pendingProjection);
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
            // 临时摘除 snapshot 后再调用 delegate.stop()，保留原生 NAS sync 与 running/workspaceRootReady 状态切换，
            // 同时跳过官方未排除 node_modules/uploads 的裸 tar 快照逻辑。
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
        String workspaceRoot = resolveWorkspaceRoot();
        WorkspaceSpec wsSpec = state != null ? state.getWorkspaceSpec() : null;
        String tarCmd = buildBoundedPersistTarCommand(workspaceRoot, wsSpec);

        try {
            ExecResult tarRes = delegate.exec(null, tarCmd, PERSIST_TAR_TIMEOUT_SECONDS);
            if (!tarRes.ok()) {
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_ARCHIVE_WRITE_ERROR,
                        "AgentRun workspace snapshot tar failed: " + tarRes.combinedOutput());
            }
            long size = parsePositiveLong(tarRes.stdout());
            if (size > StdinDockerSandbox.MAX_PERSIST_SNAPSHOT_BYTES) {
                log.warn("AgentRun 沙箱工作区快照体积超过安全上限 ({} > {} bytes)，已熔断中止持久化",
                        size, StdinDockerSandbox.MAX_PERSIST_SNAPSHOT_BYTES);
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_ARCHIVE_WRITE_ERROR,
                        "Workspace snapshot exceeded safety limit of "
                                + StdinDockerSandbox.MAX_PERSIST_SNAPSHOT_BYTES + " bytes (actual=" + size + ")");
            }
            if (size == 0) {
                return InputStream.nullInputStream();
            }
            byte[] archiveBytes = downloadFile(TMP_SNAPSHOT_TAR);
            return new ByteArrayInputStream(archiveBytes);
        } finally {
            try {
                delegate.exec(null, "rm -f " + TMP_SNAPSHOT_TAR, 15);
            } catch (Exception ignored) {
                // 临时 tar 清理失败不影响快照返回
            }
        }
    }

    @Override
    public void hydrateWorkspace(InputStream archive) throws Exception {
        byte[] raw = archive != null ? archive.readAllBytes() : new byte[0];
        if (raw.length == 0) {
            return;
        }
        String workspaceRoot = resolveWorkspaceRoot();
        uploadFile(TMP_HYDRATE_ARCHIVE, raw);
        try {
            String cmd = "set -e\nmkdir -p " + shellSingleQuote(workspaceRoot)
                    + "\ntar -xf " + TMP_HYDRATE_ARCHIVE + " -C " + shellSingleQuote(workspaceRoot);
            ExecResult res = delegate.exec(null, cmd, PERSIST_TAR_TIMEOUT_SECONDS);
            if (!res.ok()) {
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_ARCHIVE_READ_ERROR,
                        "AgentRun workspace hydrate failed: " + res.combinedOutput());
            }
        } finally {
            try {
                delegate.exec(null, "rm -f " + TMP_HYDRATE_ARCHIVE, 15);
            } catch (Exception ignored) {
                // 临时归档清理失败不影响主流程
            }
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
                    : java.util.Arrays.copyOfRange(content, offset, offset + len);
            String mode = offset == 0 ? "wb" : "ab";
            execWriteChunk(target, mode, encoder.encodeToString(slice));
        }
    }

    @Override
    public byte[] downloadFile(String remotePath) throws Exception {
        String target = resolveRemotePath(remotePath);
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        Base64.Decoder decoder = Base64.getDecoder();
        long offset = 0;
        while (true) {
            String cmd = "python3 -c " + shellSingleQuote(PYTHON_READ_CHUNK_SCRIPT)
                    + " " + shellSingleQuote(target)
                    + " " + offset
                    + " " + DOWNLOAD_CHUNK_BYTES;
            ExecResult res = delegate.exec(null, cmd, TRANSFER_TIMEOUT_SECONDS);
            if (!res.ok()) {
                throw new IOException("AgentRun file download failed for " + target + ": " + res.combinedOutput());
            }
            String payload = res.stdout() != null ? res.stdout().trim() : "";
            int firstColon = payload.indexOf(':');
            int secondColon = firstColon >= 0 ? payload.indexOf(':', firstColon + 1) : -1;
            if (firstColon < 0 || secondColon < 0) {
                throw new IOException("Malformed chunk header while downloading " + target);
            }
            long totalSize = Long.parseLong(payload.substring(0, firstColon));
            if (totalSize > MAX_DOWNLOAD_BYTES) {
                throw new IOException("File exceeds AgentRun download limit (" + MAX_DOWNLOAD_BYTES
                        + " bytes): " + target + " (" + totalSize + " bytes)");
            }
            boolean eof = "1".equals(payload.substring(firstColon + 1, secondColon));
            String b64 = payload.substring(secondColon + 1);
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
     * 构造带依赖排除项与体积输出的快照打包命令，直接复用 {@link StdinDockerSandbox#SNAPSHOT_EXCLUDES}。
     */
    static String buildBoundedPersistTarCommand(String workspaceRoot, WorkspaceSpec workspaceSpec) {
        StringBuilder sb = new StringBuilder(384);
        sb.append("set -e\nrm -f ").append(TMP_SNAPSHOT_TAR).append("\ntar");
        if (workspaceSpec != null) {
            for (String arg : WorkspaceMountSupport.tarExcludeArgsForBindMounts(workspaceSpec)) {
                sb.append(' ').append(shellSingleQuote(arg));
            }
        }
        for (String exclude : StdinDockerSandbox.SNAPSHOT_EXCLUDES) {
            sb.append(" --exclude=").append(shellSingleQuote(exclude));
        }
        sb.append(" -czf ").append(TMP_SNAPSHOT_TAR)
                .append(" -C ").append(shellSingleQuote(workspaceRoot))
                .append(" .\nstat -c %s ").append(TMP_SNAPSHOT_TAR);
        return sb.toString();
    }

    private void applyFastGzipProjection(WorkspaceProjectionApplier.ProjectionPayload payload) throws Exception {
        byte[] gzBytes = gzip(payload.tarBytes());
        String workspaceRoot = resolveWorkspaceRoot();
        uploadFile(TMP_PROJECTION_TAR_GZ, gzBytes);
        try {
            String cmd = "set -e\nmkdir -p " + shellSingleQuote(workspaceRoot)
                    + "\ntar -xzf " + TMP_PROJECTION_TAR_GZ + " -C " + shellSingleQuote(workspaceRoot);
            ExecResult res = delegate.exec(null, cmd, TRANSFER_TIMEOUT_SECONDS);
            if (!res.ok()) {
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_START_ERROR,
                        "AgentRun fast projection extract failed: " + res.combinedOutput());
            }
            log.info("[sandbox-agentrun] 高速投影完成：files={}, rawBytes={}, gzipBytes={}, root={}",
                    payload.fileCount(), payload.tarBytes().length, gzBytes.length, workspaceRoot);
        } finally {
            try {
                delegate.exec(null, "rm -f " + TMP_PROJECTION_TAR_GZ, 15);
            } catch (Exception ignored) {
                // 临时投影归档清理失败不影响主流程
            }
        }
    }

    static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, raw.length / 4));
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        }
        return out.toByteArray();
    }

    private void execWriteChunk(String target, String mode, String base64Payload) throws Exception {
        String cmd = "python3 -c " + shellSingleQuote(PYTHON_WRITE_CHUNK_SCRIPT)
                + " " + shellSingleQuote(target)
                + " " + shellSingleQuote(mode)
                + " " + shellSingleQuote(base64Payload);
        ExecResult res = delegate.exec(null, cmd, TRANSFER_TIMEOUT_SECONDS);
        if (!res.ok()) {
            throw new IOException("AgentRun file upload failed for " + target + ": " + res.combinedOutput());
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
        if (state instanceof AgentRunSandboxState arState
                && arState.getWorkspaceRoot() != null && !arState.getWorkspaceRoot().isBlank()) {
            return arState.getWorkspaceRoot();
        }
        if (state != null && state.getWorkspaceSpec() != null
                && state.getWorkspaceSpec().getRoot() != null && !state.getWorkspaceSpec().getRoot().isBlank()) {
            return state.getWorkspaceSpec().getRoot();
        }
        return DEFAULT_WORKSPACE_ROOT;
    }

    private static long parsePositiveLong(String stdout) {
        if (stdout == null || stdout.isBlank()) {
            return 0L;
        }
        String[] lines = stdout.trim().split("\\R");
        return Long.parseLong(lines[lines.length - 1].trim());
    }

    private static String shellSingleQuote(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
