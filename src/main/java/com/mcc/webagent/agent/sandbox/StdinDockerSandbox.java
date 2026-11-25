package com.mcc.webagent.agent.sandbox;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.SandboxException;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandbox;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxState;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Stdin 管道传参的 Docker 沙箱实现，解决官方 {@link DockerSandbox} 在 Windows 宿主机上的两大缺陷：
 * <ol>
 *   <li>原生 {@code docker exec ... sh -c <command>} 经 Windows {@code CreateProcess} 传参时会吞掉双引号（Issue #3850），
 *       导致 {@code edit_file}、{@code grep_files} 与含双引号的 shell 命令全部语法报错；
 *       本类统一改用 {@code docker exec -i -w <workspaceRoot> <containerId> sh -s} 从 stdin 喂脚本，全平台零转义差异。</li>
 *   <li>原生 {@link #uploadFile} 通过 {@code docker cp} 写入容器，在 Windows Docker Desktop 下产出 {@code root:root} 属主，
 *       导致容器内非 root 用户（{@code agent}）二次编辑时报 {@code PermissionError}；
 *       本类改用 {@code docker exec mkdir -p} + {@code docker exec -i dd of=<path> status=none}，以容器当前用户原样落盘。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-11-25
 */
public class StdinDockerSandbox extends DockerSandbox {

    /**
     * 与父类保持一致的单流输出截断上限（512KB）。
     */
    private static final int OUTPUT_TRUNCATE_BYTES = 512 * 1024;

    /**
     * 目录创建命令超时时间（秒）。
     */
    private static final int MKDIR_TIMEOUT_SECONDS = 30;

    /**
     * 单文件写入命令超时时间（秒）。
     */
    private static final int UPLOAD_TIMEOUT_SECONDS = 120;

    /**
     * 流读取缓冲区大小（8KB）。
     */
    private static final int IO_BUFFER_SIZE = 8192;

    /**
     * 容器内默认工作区根路径兜底值。
     */
    private static final String DEFAULT_WORKSPACE_ROOT = "/workspace";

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
    public void uploadFile(String remotePath, byte[] content) throws Exception {
        if (content == null) {
            throw new IllegalArgumentException("File content must not be null");
        }
        String containerId = requireContainerId();
        String containerPath = validateAndResolveUploadPath(remotePath);
        String parentDir = extractParentDir(containerPath);

        // 先以容器默认用户创建父目录（无 shell、无引号）
        if (!"/".equals(parentDir)) {
            ProcessResult mkdirRes = runProcessWithStdin(
                    List.of("docker", "exec", containerId, "mkdir", "-p", parentDir),
                    null,
                    MKDIR_TIMEOUT_SECONDS,
                    "mkdir -p " + parentDir);
            if (mkdirRes.exitCode() != 0) {
                throw new SandboxException.ExecException(
                        mkdirRes.exitCode(), mkdirRes.stdout(), mkdirRes.stderr());
            }
        }

        // 通过 dd 从 stdin 原始二进制落盘，绕开 docker cp 的 root:root 属主问题与宿主机临时文件
        ProcessResult writeRes = runProcessWithStdin(
                List.of("docker", "exec", "-i", containerId, "dd", "of=" + containerPath, "status=none"),
                content,
                UPLOAD_TIMEOUT_SECONDS,
                "dd of=" + containerPath);
        if (writeRes.exitCode() != 0) {
            throw new SandboxException.ExecException(
                    writeRes.exitCode(), writeRes.stdout(), writeRes.stderr());
        }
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

    /**
     * 提取规范化 POSIX 路径的父目录。
     */
    static String extractParentDir(String absolutePosixPath) {
        int slash = absolutePosixPath.lastIndexOf('/');
        return slash > 0 ? absolutePosixPath.substring(0, slash) : "/";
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

        CompletableFuture<StreamCapture> stdoutFuture = readStreamAsync(process.getInputStream());
        CompletableFuture<StreamCapture> stderrFuture = readStreamAsync(process.getErrorStream());
        CompletableFuture<Void> stdinFuture = writeStdinAsync(process.getOutputStream(), stdinBytes);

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
        CompletableFuture<Void> future = new CompletableFuture<>();
        Thread.ofVirtual().name("docker-stdin-writer").start(() -> {
            try (OutputStream stream = out) {
                if (data != null && data.length > 0) {
                    stream.write(data);
                    stream.flush();
                }
            } catch (IOException ignored) {
                // 容器提前退出关闭管道属于正常竞态，最终状态由进程退出码与 stderr 决定
            } finally {
                future.complete(null);
            }
        });
        return future;
    }

    private static CompletableFuture<StreamCapture> readStreamAsync(InputStream in) {
        CompletableFuture<StreamCapture> future = new CompletableFuture<>();
        Thread.ofVirtual().name("docker-stream-reader").start(() -> {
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
                future.complete(new StreamCapture(buffer.toString(StandardCharsets.UTF_8), truncated));
            } catch (IOException e) {
                future.complete(new StreamCapture("", false));
            }
        });
        return future;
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

    private record StreamCapture(String text, boolean truncated) {
    }

    private record ProcessResult(int exitCode, String stdout, String stderr, boolean truncated) {
    }
}
