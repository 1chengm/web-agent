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
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于 Stdin 管道传参的 Docker 沙箱实现，解决官方 {@link DockerSandbox} 的三项核心缺陷：
 * <ol>
 *   <li>原生 {@code docker exec ... sh -c <command>} 经 Windows {@code CreateProcess} 传参时会吞掉双引号（Issue #3850），
 *       导致 {@code edit_file}、{@code grep_files} 与含双引号的 shell 命令全部语法报错；
 *       本类统一改用 {@code docker exec -i -w <workspaceRoot> <containerId> sh -s} 从 stdin 喂脚本，全平台零转义差异。</li>
 *   <li>原生 {@link #uploadFile} 通过 {@code docker cp} 写入容器，在 Windows Docker Desktop 下产出 {@code root:root} 属主，
 *       且批量写入时逐文件创建子进程；本类统一通过 {@link #uploadFilesBatch} 将单文件或多文件打包为内存 POSIX tar 流，
 *       以单次 {@code docker exec -i <cid> tar -xf - -C <workspaceRoot>} 原子落盘，既保持容器非 root 属主，
 *       又将 20 文件批量写的 40 次 {@code docker exec} 进程开销收敛为 1 次。</li>
 *   <li>覆写 {@link #doPersistWorkspace()} 在 {@code tar} 命令层硬排除 {@code node_modules / dist / .git / .pnpm-store / .vite}，
 *       并设置 {@value #MAX_PERSIST_SNAPSHOT_BYTES} 字节硬上限，彻底杜绝清理失败时将数百 MB 依赖误写入 PostgreSQL 快照表。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-11-25
 */
@Slf4j
public class StdinDockerSandbox extends DockerSandbox {

    /**
     * 与父类保持一致的单流输出截断上限（512KB）。
     */
    private static final int OUTPUT_TRUNCATE_BYTES = 512 * 1024;

    /**
     * 快照归档体积硬上限（16MB）：正常源码工作区通常小于 1MB，超限立即熔断以保护 JVM 与数据库。
     */
    public static final int MAX_PERSIST_SNAPSHOT_BYTES = 16 * 1024 * 1024;

    /**
     * 工作区快照打包命令超时时间（秒）。
     */
    private static final int PERSIST_TAR_TIMEOUT_SECONDS = 120;

    /**
     * 快照打包时强制排除的构建依赖、Skill 缓存、Python 临时产物与用户上传目录
     * （同时提供带 {@code ./} 前缀与裸名，兼容不同 tar 匹配规则）。
     */
    public static final List<String> SNAPSHOT_EXCLUDES = List.of(
            "./node_modules", "node_modules",
            "./dist", "dist",
            "./.git", ".git",
            "./.pnpm-store", ".pnpm-store",
            "./.vite", ".vite",
            "./.skills-cache", ".skills-cache",
            "./__pycache__", "__pycache__",
            "./.venv", ".venv",
            "./uploads", "uploads");

    /**
     * 拼装用于站点源码包（{@code src.tar.gz}）的 {@code tar --exclude} 参数串（复用 {@link #SNAPSHOT_EXCLUDES} 并追加 {@code .env*}）。
     */
    public static String buildSourcePackExcludeFlags() {
        StringBuilder sb = new StringBuilder(256);
        for (String pattern : SNAPSHOT_EXCLUDES) {
            sb.append(" --exclude='").append(pattern).append('\'');
        }
        sb.append(" --exclude='./.env' --exclude='.env' --exclude='./.env.*' --exclude='.env.*'");
        return sb.toString();
    }

    /**
     * tar 条目可执行文件权限（0755，用于 Skill scripts/ 目录脚本）。
     */
    public static final int TAR_EXECUTABLE_MODE = 0755;

    /**
     * 带显式 POSIX 权限位的批量上传条目。
     */
    public record UploadEntry(String path, byte[] content, int mode) {
    }

    /**
     * 文件写入（单文件或批量 tar）命令超时时间（秒）。
     */
    private static final int UPLOAD_TIMEOUT_SECONDS = 120;

    /**
     * 流读取缓冲区大小（8KB）。
     */
    private static final int IO_BUFFER_SIZE = 8192;

    /**
     * tar 条目默认普通文件权限（0644）。
     */
    private static final int TAR_FILE_MODE = 0644;

    /**
     * 容器内默认工作区根路径兜底值。
     */
    private static final String DEFAULT_WORKSPACE_ROOT = "/workspace";

    private static final AtomicLong IO_THREAD_SEQ = new AtomicLong(1);

    /**
     * 专用守护平台线程池：承载 {@link Process} 的阻塞式 OS 管道读写（stdin/stdout/stderr），
     * 避免 JDK 21 虚拟线程在原生管道 I/O 与锁竞争下发生载体线程钉死与饿死死锁。
     */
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
        byte[] archiveBytes;
        try {
            archiveBytes = readBoundedSnapshotStream(process.getInputStream(), MAX_PERSIST_SNAPSHOT_BYTES);
            boolean finished = process.waitFor(PERSIST_TAR_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                cancelQuietly(stderrFuture);
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_ARCHIVE_WRITE_ERROR,
                        "Workspace snapshot tar timed out for container " + containerId);
            }
            int exitCode = process.exitValue();
            if (exitCode != 0) {
                String stderr = getCapture(stderrFuture).text();
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_ARCHIVE_WRITE_ERROR,
                        "Workspace snapshot tar failed (exit=" + exitCode + "): " + stderr);
            }
            return new ByteArrayInputStream(archiveBytes);
        } catch (SnapshotSizeExceededException e) {
            process.destroyForcibly();
            cancelQuietly(stderrFuture);
            log.warn("沙箱工作区快照体积超过安全上限 ({} bytes)，已熔断中止持久化：containerId={}",
                    MAX_PERSIST_SNAPSHOT_BYTES, containerId);
            throw new SandboxException.SandboxRuntimeException(
                    SandboxErrorCode.WORKSPACE_ARCHIVE_WRITE_ERROR, e.getMessage());
        } catch (InterruptedException e) {
            process.destroyForcibly();
            cancelQuietly(stderrFuture);
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    @Override
    public void uploadFile(String remotePath, byte[] content) throws Exception {
        if (content == null) {
            throw new IllegalArgumentException("File content must not be null");
        }
        uploadFilesBatch(List.of(Map.entry(remotePath, content)));
    }

    /**
     * 将多个工作区文件打包为单个内存 POSIX tar 流，并通过单次 {@code docker exec -i <cid> tar -xf - -C <workspaceRoot>}
     * 原子写入容器，避免逐文件写入触发数十次 {@code docker exec} 进程风暴，同时保持容器当前用户属主。
     *
     * @param files 待写入的 {@code (路径, UTF-8/二进制内容)} 列表
     * @throws Exception 路径越界、打包失败或容器解压失败时抛出
     */
    public void uploadFilesBatch(List<Map.Entry<String, byte[]>> files) throws Exception {
        if (files == null || files.isEmpty()) {
            return;
        }
        List<UploadEntry> entries = new ArrayList<>(files.size());
        for (Map.Entry<String, byte[]> entry : files) {
            if (entry == null) {
                throw new IllegalArgumentException("File entry must not be null");
            }
            entries.add(new UploadEntry(entry.getKey(), entry.getValue(), TAR_FILE_MODE));
        }
        uploadFilesBatchWithModes(entries);
    }

    /**
     * 将带显式 POSIX 权限位的多个文件打包为单个内存 POSIX tar 流并原子写入容器
     * （例如 Skill {@code scripts/} 下脚本赋 {@code 0755}，普通文件赋 {@code 0644}）。
     */
    public void uploadFilesBatchWithModes(List<UploadEntry> files) throws Exception {
        if (files == null || files.isEmpty()) {
            return;
        }
        String containerId = requireContainerId();
        String workspaceRoot = normalizePosixAbsolute(resolveWorkspaceRoot());
        byte[] tarBytes = buildBatchTarBytesWithModes(files);

        ProcessResult res = runProcessWithStdin(
                List.of("docker", "exec", "-i", containerId, "tar", "-xf", "-", "-C", workspaceRoot),
                tarBytes,
                UPLOAD_TIMEOUT_SECONDS,
                "tar -xf - -C " + workspaceRoot + " (" + files.size() + " files)");
        if (res.exitCode() != 0) {
            throw new SandboxException.ExecException(res.exitCode(), res.stdout(), res.stderr());
        }
    }

    /**
     * 构造快照持久化 {@code tar} 命令参数，在框架绑定挂载排除项之外强制追加依赖与构建产物排除规则。
     */
    static List<String> buildPersistTarCommand(String containerId, String workspaceRoot, WorkspaceSpec workspaceSpec) {
        List<String> argv = new ArrayList<>(24);
        argv.add("docker");
        argv.add("exec");
        argv.add(containerId);
        argv.add("tar");
        if (workspaceSpec != null) {
            argv.addAll(WorkspaceMountSupport.tarExcludeArgsForBindMounts(workspaceSpec));
        }
        for (String exclude : SNAPSHOT_EXCLUDES) {
            argv.add("--exclude=" + exclude);
        }
        argv.add("-cf");
        argv.add("-");
        argv.add("-C");
        argv.add(workspaceRoot);
        argv.add(".");
        return argv;
    }

    /**
     * 读取有界快照输入流：一旦总字节数超过 {@code maxBytes} 立即抛出 {@link SnapshotSizeExceededException}，
     * 避免异常超大归档撑爆 JVM 堆内存或写入数据库。
     */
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

    /**
     * 将待写入文件列表校验后打包为标准 POSIX tar 字节数组，条目路径均为相对于 {@code workspaceRoot} 的安全相对路径。
     */
    byte[] buildBatchTarBytes(List<Map.Entry<String, byte[]>> files) throws IOException {
        List<UploadEntry> entries = new ArrayList<>(files.size());
        for (Map.Entry<String, byte[]> entry : files) {
            if (entry == null) {
                throw new IllegalArgumentException("File entry must not be null");
            }
            entries.add(new UploadEntry(entry.getKey(), entry.getValue(), TAR_FILE_MODE));
        }
        return buildBatchTarBytesWithModes(entries);
    }

    /**
     * 将待写入文件列表（含 POSIX mode）校验后打包为标准 POSIX tar 字节数组。
     */
    byte[] buildBatchTarBytesWithModes(List<UploadEntry> files) throws IOException {
        String workspaceRoot = normalizePosixAbsolute(resolveWorkspaceRoot());
        String prefix = "/".equals(workspaceRoot) ? "/" : workspaceRoot + "/";

        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(4096, files.size() * 1024));
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(out, StandardCharsets.UTF_8.name())) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            for (UploadEntry entry : files) {
                if (entry == null) {
                    throw new IllegalArgumentException("File entry must not be null");
                }
                byte[] content = entry.content();
                if (content == null) {
                    throw new IllegalArgumentException("File content must not be null: " + entry.path());
                }
                String containerPath = validateAndResolveUploadPath(entry.path());
                String relativePath = containerPath.substring(prefix.length());

                TarArchiveEntry tarEntry = new TarArchiveEntry(relativePath);
                tarEntry.setSize(content.length);
                tarEntry.setMode(entry.mode() > 0 ? entry.mode() : TAR_FILE_MODE);
                tar.putArchiveEntry(tarEntry);
                tar.write(content);
                tar.closeArchiveEntry();
            }
            tar.finish();
        }
        return out.toByteArray();
    }

    /**
     * 校验上传目标路径必须落在当前工作区根目录内，防止路径穿越。
     *
     * @param remotePath 相对或绝对目标路径
     * @return 规范化后的容器内绝对路径
     */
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

    /**
     * 规范化 POSIX 绝对路径，解析其中的 {@code .} 与 {@code ..} 段。
     */
    static String normalizePosixAbsolute(String rawPath) {
        String unix = rawPath.replace('\\', '/');
        String normalized = Path.of(unix).normalize().toString().replace('\\', '/');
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

    /**
     * 使用虚拟线程并发泵送 stdin/stdout/stderr，避免大输出或大文件写入阻塞死锁，
     * 严格遵守有界资源与超时强制销毁约束。
     */
    private ProcessResult runProcessWithStdin(
            List<String> argv,
            byte[] stdinBytes,
            int timeoutSeconds,
            String displayCommand) throws Exception {
        Process process = new ProcessBuilder(argv).start();

        CompletableFuture<Void> stdinFuture = writeStdinAsync(process.getOutputStream(), stdinBytes);
        CompletableFuture<StreamCapture> stdoutFuture = readStreamAsync(process.getInputStream());
        CompletableFuture<StreamCapture> stderrFuture = readStreamAsync(process.getErrorStream());

        try {
            boolean finished = process.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                cancelQuietly(stdinFuture);
                cancelQuietly(stdoutFuture);
                cancelQuietly(stderrFuture);
                throw new SandboxException.ExecTimeoutException(displayCommand, timeoutSeconds);
            }
            joinStdinQuietly(stdinFuture);
            StreamCapture stdout = getCapture(stdoutFuture);
            StreamCapture stderr = getCapture(stderrFuture);
            return new ProcessResult(
                    process.exitValue(),
                    stdout.text(),
                    stderr.text(),
                    stdout.truncated() || stderr.truncated());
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
                // 容器提前退出关闭管道属于正常竞态，最终状态由进程退出码与 stderr 决定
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

    private static void cancelQuietly(CompletableFuture<?> future) {
        future.cancel(true);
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
