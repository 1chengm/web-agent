package com.mcc.webagent.agent.sandbox;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.SandboxErrorCode;
import io.agentscope.harness.agent.sandbox.SandboxException;
import io.agentscope.harness.agent.sandbox.WorkspaceMountSupport;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandbox;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxState;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于 Stdin 管道传参的 Docker 沙箱实现，解决官方 {@link DockerSandbox} 的三项核心缺陷：
 * <ol>
 *   <li>通过 {@code docker exec -i -w <workspaceRoot> <cid> sh -s} 从 stdin 喂脚本，避免 Windows 吞双引号；</li>
 *   <li>通过内存 POSIX tar + {@code docker exec -i <cid> tar -xf - -C <workspaceRoot>} 落盘文件，保持非 root 属主；</li>
 *   <li>覆写 {@link #doPersistWorkspace()} 强制应用 {@link SandboxArchivePolicy#SNAPSHOT_EXCLUDES} 与 16MB 熔断上限。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-11-25
 */
@Slf4j
public class StdinDockerSandbox extends DockerSandbox {

    private static final int OUTPUT_TRUNCATE_BYTES = 512 * 1024;
    private static final int PERSIST_TAR_TIMEOUT_SECONDS = 120;
    private static final int UPLOAD_TIMEOUT_SECONDS = 120;
    private static final int IO_BUFFER_SIZE = 8192;
    private static final int TAR_FILE_MODE = 0644;
    private static final String DEFAULT_WORKSPACE_ROOT = "/workspace";

    private static final AtomicLong IO_THREAD_SEQ = new AtomicLong(1);

    /** 专用守护平台线程池承载阻塞式 OS 管道 I/O，避免 JDK 21 虚拟线程载体钉死。 */
    private static final ExecutorService PROCESS_IO_EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "docker-process-io-" + IO_THREAD_SEQ.getAndIncrement());
        thread.setDaemon(true);
        return thread;
    });

    private final DockerSandboxState stateRef;

    public StdinDockerSandbox(DockerSandboxState dockerState) {
        super(dockerState);
        this.stateRef = dockerState;
    }

    @Override
    protected ExecResult doExec(RuntimeContext ctx, String command, int timeoutSeconds) throws Exception {
        String containerId = requireContainerId();
        String workspaceRoot = resolveWorkspaceRoot();
        List<String> argv = List.of("docker", "exec", "-i", "-w", workspaceRoot, containerId, "sh", "-s");
        byte[] scriptBytes = ((command != null ? command : "") + "\n").getBytes(StandardCharsets.UTF_8);

        ProcessResult result = runProcessWithStdin(argv, scriptBytes, timeoutSeconds, command);
        ExecResult execResult = new ExecResult(
                result.exitCode(), result.stdout(), result.stderr(), result.truncated());
        if (!execResult.ok()) {
            throw new SandboxException.ExecException(result.exitCode(), result.stdout(), result.stderr());
        }
        return execResult;
    }

    @Override
    protected InputStream doPersistWorkspace() throws Exception {
        String containerId = requireContainerId();
        String workspaceRoot = resolveWorkspaceRoot();
        List<String> argv = buildPersistTarCommand(containerId, workspaceRoot, resolveWorkspaceSpec());

        Process process = new ProcessBuilder(argv).start();
        CompletableFuture<StreamCapture> stderrFuture = readStreamAsync(process.getErrorStream());
        try {
            byte[] archiveBytes = readBoundedSnapshotStream(
                    process.getInputStream(), SandboxArchivePolicy.MAX_SNAPSHOT_BYTES);
            if (!process.waitFor(PERSIST_TAR_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                stderrFuture.cancel(true);
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_ARCHIVE_WRITE_ERROR,
                        "Workspace snapshot tar timed out for container " + containerId);
            }
            int exitCode = process.exitValue();
            if (exitCode != 0) {
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_ARCHIVE_WRITE_ERROR,
                        "Workspace snapshot tar failed (exit=" + exitCode + "): " + getCapture(stderrFuture).text());
            }
            return new ByteArrayInputStream(archiveBytes);
        } catch (SnapshotSizeExceededException e) {
            process.destroyForcibly();
            stderrFuture.cancel(true);
            log.warn("Docker 沙箱工作区快照体积超过安全上限 ({} bytes)，已熔断中止持久化：containerId={}",
                    SandboxArchivePolicy.MAX_SNAPSHOT_BYTES, containerId);
            throw new SandboxException.SandboxRuntimeException(
                    SandboxErrorCode.WORKSPACE_ARCHIVE_WRITE_ERROR, e.getMessage());
        } catch (InterruptedException e) {
            process.destroyForcibly();
            stderrFuture.cancel(true);
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    @Override
    public void uploadFile(String remotePath, byte[] content) throws Exception {
        if (content == null) {
            throw new IllegalArgumentException("File content must not be null");
        }
        String containerId = requireContainerId();
        String workspaceRoot = normalizePosixAbsolute(resolveWorkspaceRoot());
        byte[] tarBytes = buildSingleFileTarBytes(remotePath, content);

        ProcessResult res = runProcessWithStdin(
                List.of("docker", "exec", "-i", containerId, "tar", "-xf", "-", "-C", workspaceRoot),
                tarBytes,
                UPLOAD_TIMEOUT_SECONDS,
                "tar -xf - -C " + workspaceRoot);
        if (res.exitCode() != 0) {
            throw new SandboxException.ExecException(res.exitCode(), res.stdout(), res.stderr());
        }
    }

    static List<String> buildPersistTarCommand(String containerId, String workspaceRoot, WorkspaceSpec workspaceSpec) {
        List<String> argv = new ArrayList<>(24);
        argv.add("docker");
        argv.add("exec");
        argv.add(containerId);
        argv.add("tar");
        if (workspaceSpec != null) {
            argv.addAll(WorkspaceMountSupport.tarExcludeArgsForBindMounts(workspaceSpec));
        }
        for (String exclude : SandboxArchivePolicy.SNAPSHOT_EXCLUDES) {
            argv.add("--exclude=" + exclude);
        }
        argv.add("-cf");
        argv.add("-");
        argv.add("-C");
        argv.add(workspaceRoot);
        argv.add(".");
        return argv;
    }

    static byte[] readBoundedSnapshotStream(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(8192);
        byte[] chunk = new byte[IO_BUFFER_SIZE];
        int total = 0;
        int read;
        while ((read = in.read(chunk)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new SnapshotSizeExceededException(
                        "Workspace snapshot exceeded safety limit of " + maxBytes + " bytes");
            }
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }

    byte[] buildSingleFileTarBytes(String remotePath, byte[] content) throws IOException {
        String workspaceRoot = normalizePosixAbsolute(resolveWorkspaceRoot());
        String prefix = "/".equals(workspaceRoot) ? "/" : workspaceRoot + "/";
        String containerPath = validateAndResolveUploadPath(remotePath);
        String relativePath = containerPath.substring(prefix.length());

        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(4096, content.length + 1024));
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(out, StandardCharsets.UTF_8.name())) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            TarArchiveEntry tarEntry = new TarArchiveEntry(relativePath);
            tarEntry.setSize(content.length);
            tarEntry.setMode(TAR_FILE_MODE);
            tar.putArchiveEntry(tarEntry);
            tar.write(content);
            tar.closeArchiveEntry();
            tar.finish();
        }
        return out.toByteArray();
    }

    String validateAndResolveUploadPath(String remotePath) {
        if (remotePath == null || remotePath.isBlank()) {
            throw new IllegalArgumentException("Upload path must not be blank");
        }
        String workspaceRoot = normalizePosixAbsolute(resolveWorkspaceRoot());
        String raw = remotePath.trim().replace('\\', '/');
        String candidate = raw.startsWith("/") ? raw : workspaceRoot + "/" + raw;
        String normalized = normalizePosixAbsolute(candidate);

        String requiredPrefix = "/".equals(workspaceRoot) ? "/" : workspaceRoot + "/";
        if (normalized.equals(workspaceRoot) || !normalized.startsWith(requiredPrefix)) {
            throw new IllegalArgumentException("Upload path escapes workspace root: " + remotePath);
        }
        return normalized;
    }

    static String normalizePosixAbsolute(String rawPath) {
        String normalized = Path.of(rawPath.replace('\\', '/')).normalize().toString().replace('\\', '/');
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private String requireContainerId() {
        String containerId = stateRef != null ? stateRef.getContainerId() : null;
        if (containerId == null || containerId.isBlank()) {
            throw new IllegalStateException("Docker container is unavailable");
        }
        return containerId;
    }

    private String resolveWorkspaceRoot() {
        String root = stateRef != null ? stateRef.getWorkspaceRoot() : null;
        return (root != null && !root.isBlank()) ? root : DEFAULT_WORKSPACE_ROOT;
    }

    private WorkspaceSpec resolveWorkspaceSpec() {
        return getState() != null ? getState().getWorkspaceSpec() : null;
    }

    private ProcessResult runProcessWithStdin(
            List<String> argv, byte[] stdinBytes, int timeoutSeconds, String displayCommand) throws Exception {
        Process process = new ProcessBuilder(argv).start();
        CompletableFuture<Void> stdinFuture = writeStdinAsync(process.getOutputStream(), stdinBytes);
        CompletableFuture<StreamCapture> stdoutFuture = readStreamAsync(process.getInputStream());
        CompletableFuture<StreamCapture> stderrFuture = readStreamAsync(process.getErrorStream());

        try {
            if (!process.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                stdinFuture.cancel(true);
                stdoutFuture.cancel(true);
                stderrFuture.cancel(true);
                throw new SandboxException.ExecTimeoutException(displayCommand, timeoutSeconds);
            }
            joinStdinQuietly(stdinFuture);
            StreamCapture stdout = getCapture(stdoutFuture);
            StreamCapture stderr = getCapture(stderrFuture);
            return new ProcessResult(
                    process.exitValue(), stdout.text(), stderr.text(), stdout.truncated() || stderr.truncated());
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    private static CompletableFuture<Void> writeStdinAsync(OutputStream out, byte[] data) {
        return CompletableFuture.runAsync(() -> {
            try (OutputStream stream = out) {
                if (data != null && data.length > 0) {
                    stream.write(data);
                    stream.flush();
                }
            } catch (IOException ignored) {
                // 容器提前退出关闭管道属于正常竞态，最终状态由退出码与 stderr 决定
            }
        }, PROCESS_IO_EXECUTOR);
    }

    private static CompletableFuture<StreamCapture> readStreamAsync(InputStream in) {
        return CompletableFuture.supplyAsync(() -> {
            try (InputStream stream = in) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream(1024);
                byte[] chunk = new byte[IO_BUFFER_SIZE];
                boolean truncated = false;
                int read;
                while ((read = stream.read(chunk)) != -1) {
                    int remaining = OUTPUT_TRUNCATE_BYTES - buffer.size();
                    if (remaining > 0) {
                        buffer.write(chunk, 0, Math.min(read, remaining));
                    }
                    if (read > remaining) {
                        truncated = true;
                    }
                }
                return new StreamCapture(buffer.toString(StandardCharsets.UTF_8), truncated);
            } catch (IOException e) {
                return new StreamCapture("", false);
            }
        }, PROCESS_IO_EXECUTOR);
    }

    private static StreamCapture getCapture(CompletableFuture<StreamCapture> future)
            throws ExecutionException, InterruptedException {
        return future.get();
    }

    private static void joinStdinQuietly(CompletableFuture<Void> future) {
        try {
            future.get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            future.cancel(true);
        }
    }

    static final class SnapshotSizeExceededException extends IOException {
        SnapshotSizeExceededException(String message) {
            super(message);
        }
    }

    private record StreamCapture(String text, boolean truncated) {
    }

    private record ProcessResult(int exitCode, String stdout, String stderr, boolean truncated) {
    }
}
