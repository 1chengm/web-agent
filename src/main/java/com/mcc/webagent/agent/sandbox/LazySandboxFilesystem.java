package com.mcc.webagent.agent.sandbox;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileDownloadResponse;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import io.agentscope.harness.agent.filesystem.sandbox.SandboxBackedFilesystem;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 懒启动沙箱文件系统（继承 {@link SandboxBackedFilesystem}）：
 * <ol>
 *   <li>作为 {@code SandboxBackedFilesystem} 子类，配合 {@code RoutedSandboxFilesystem} 传入
 *       {@code HarnessAgent.Builder.abstractFilesystem(...)} 时，AgentScope 2.0.5 会自动识别为
 *       {@code ShellPathPolicy.sandbox("/workspace")} 并注册 {@code execute} 工具；</li>
 *   <li>在纯讨论轮次不触碰 Docker；首次触发 {@code execute / uploadFiles / downloadFiles} 时自动触发容器懒启动；</li>
 *   <li>当底层容器为 {@link StdinDockerSandbox} 时统一走单次 tar 批量写入，消除外部多处 {@code instanceof} 分支。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-19
 */
public class LazySandboxFilesystem extends SandboxBackedFilesystem {

    private final LazyTaskSandboxSession session;

    LazySandboxFilesystem(LazyTaskSandboxSession session) {
        this.session = Objects.requireNonNull(session, "session must not be null");
    }

    /**
     * 供同包会话初始化/清理直调底层执行，不重复触发懒启动。
     */
    ExecuteResponse executeRaw(RuntimeContext ctx, String command, Integer timeoutSeconds) {
        return super.execute(ctx, command, timeoutSeconds);
    }

    /**
     * 构建期 {@code WorkspaceManager.validate()} 会传入空 {@link RuntimeContext} 探测 {@code AGENTS.md}；
     * 在容器尚未启动时直接返回 {@code false}，避免 {@code HarnessAgent.build()} 提前拉起容器并破坏
     * {@code .skills-cache} 落盘时序。
     */
    @Override
    public boolean exists(RuntimeContext ctx, String path) {
        if (!session.isStarted()
                && (ctx == null || ctx.getSessionId() == null || ctx.getSessionId().isBlank())) {
            return false;
        }
        return super.exists(ctx, path);
    }

    @Override
    public ExecuteResponse execute(RuntimeContext ctx, String command, Integer timeoutSeconds) {
        return super.execute(session.sandboxRuntimeContext(), command, timeoutSeconds);
    }

    @Override
    public List<FileUploadResponse> uploadFiles(RuntimeContext ctx, List<Map.Entry<String, byte[]>> files) {
        RuntimeContext rtCtx = session.sandboxRuntimeContext();
        if (getSandbox() instanceof StdinDockerSandbox stdinSandbox) {
            try {
                stdinSandbox.uploadFilesBatch(files);
                return files.stream().map(e -> FileUploadResponse.success(e.getKey())).toList();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                String err = "文件写入被中断: " + e.getMessage();
                return files.stream().map(entry -> FileUploadResponse.fail(entry.getKey(), err)).toList();
            } catch (Exception e) {
                String err = "文件写入失败: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                return files.stream().map(entry -> FileUploadResponse.fail(entry.getKey(), err)).toList();
            }
        }
        return super.uploadFiles(rtCtx, files);
    }

    @Override
    public List<FileDownloadResponse> downloadFiles(RuntimeContext ctx, List<String> paths) {
        return super.downloadFiles(session.sandboxRuntimeContext(), paths);
    }
}
