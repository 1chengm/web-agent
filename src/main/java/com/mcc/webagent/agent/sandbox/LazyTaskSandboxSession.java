package com.mcc.webagent.agent.sandbox;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.SandboxProfileEnum;
import com.mcc.webagent.common.util.ArtifactFileUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileDownloadResponse;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.SandboxManager;
import io.agentscope.harness.agent.sandbox.SessionSandboxStateStore;
import lombok.Getter;
import lombok.experimental.Accessors;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * 单轮内 Lazy 懒启动的 Task 沙箱会话：
 * <ul>
 *   <li>内部唯一持有 {@link LazySandboxFilesystem} 并自管理单轮宿主机临时目录生命周期，纯讨论轮 0 锁占用、0 容器开销；</li>
 *   <li>首次调用工具时获取 {@link UserSandboxLock}、启动 {@code task:conv-{convId}} 容器并灌入 {@code .skills-cache} 与用户上传附件；</li>
 *   <li>对外提供高内聚的 {@link #execute} / {@link #downloadFiles} 门面，轮末 {@link #close()} 保证中断安全释放与快照持久化。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Slf4j
public class LazyTaskSandboxSession implements AutoCloseable {

    private static final String SANDBOX_OWNER_ID = "task";
    private static final int CLEANUP_TIMEOUT_SECONDS = 30;
    private static final String SKILLS_CACHE_DIR = ".skills-cache";
    private static final String TASK_SCRATCH_DIR_NAME = "web-agent-task-scratch";

    @Getter
    @Accessors(fluent = true)
    private final TurnExecutionContext turnContext;
    @Getter
    @Accessors(fluent = true)
    private final Path hostWorkspaceScratch;
    @Getter
    @Accessors(fluent = true)
    private final LazySandboxFilesystem filesystem;

    private final SandboxSpecFactory sandboxSpecFactory;
    private final UserSandboxLock userSandboxLock;
    private final DistributedStore distributedStore;
    private final ArtifactManager artifactManager;

    private final ReentrantLock startLock = new ReentrantLock();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean skipSnapshot = new AtomicBoolean(false);
    private final AtomicBoolean vueProjectInitialized = new AtomicBoolean(false);
    private final AtomicReference<Long> boundSiteId;

    private volatile UserSandboxLock.LockHandle userLockHandle;
    private volatile SandboxContext sandboxContext;
    private volatile SandboxManager sandboxManager;
    private volatile RuntimeContext sandboxRuntimeCtx;
    private volatile SandboxAcquireResult acquireResult;
    private volatile Sandbox sandbox;

    public LazyTaskSandboxSession(
            TurnExecutionContext turnContext,
            WebAgentProperties properties,
            SandboxSpecFactory sandboxSpecFactory,
            UserSandboxLock userSandboxLock,
            DistributedStore distributedStore,
            ArtifactManager artifactManager) {
        this.turnContext = turnContext;
        this.hostWorkspaceScratch = createTurnScratchDir(properties, turnContext.turnId());
        this.sandboxSpecFactory = sandboxSpecFactory;
        this.userSandboxLock = userSandboxLock;
        this.distributedStore = distributedStore;
        this.artifactManager = artifactManager;
        this.boundSiteId = new AtomicReference<>(turnContext.siteId());
        this.filesystem = new LazySandboxFilesystem(this);
    }

    public Long getBoundSiteId() {
        return boundSiteId.get();
    }

    public void bindSiteId(Long siteId) {
        if (siteId != null) {
            boundSiteId.set(siteId);
        }
    }

    public boolean isVueProjectInitialized() {
        return vueProjectInitialized.get();
    }

    public void markVueProjectInitialized() {
        vueProjectInitialized.set(true);
    }

    public boolean isStarted() {
        return started.get();
    }

    public void markSkipSnapshot() {
        skipSnapshot.set(true);
    }

    /**
     * 轮次异常终止时，若属于用户主动停止或线程中断则标记跳过快照，避免脏工作区落盘。
     */
    public void markSkipSnapshotIfInterrupted(Throwable throwable) {
        if (turnContext.stopRequested().get() || isInterruptedFailure(throwable)) {
            skipSnapshot.set(true);
        }
    }

    /**
     * 在当前沙箱内执行命令（自动触发懒启动）。
     */
    public ExecuteResponse execute(String command, int timeoutSeconds) {
        return filesystem.execute(null, command, timeoutSeconds);
    }

    /**
     * 从当前沙箱批量下载文件字节流（自动触发懒启动）。
     */
    public List<FileDownloadResponse> downloadFiles(List<String> containerPaths) {
        return filesystem.downloadFiles(null, containerPaths);
    }

    /**
     * 获取沙箱运行上下文（首次访问时自动幂等懒启动容器）。
     */
    public RuntimeContext sandboxRuntimeContext() {
        if (closed.get()) {
            throw new IllegalStateException("Task 沙箱会话已关闭");
        }
        if (!started.get() || sandbox == null) {
            startLock.lock();
            try {
                if (closed.get()) {
                    throw new IllegalStateException("Task 沙箱会话已关闭");
                }
                if (!started.get() || sandbox == null) {
                    startInternal();
                }
            } finally {
                startLock.unlock();
            }
        }
        return sandboxRuntimeCtx;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        boolean wasInterrupted = Thread.interrupted();
        boolean effectiveSkipSnapshot = skipSnapshot.get() || turnContext.stopRequested().get() || wasInterrupted;
        try {
            if (started.get() && sandbox != null) {
                if (!effectiveSkipSnapshot && sandboxRuntimeCtx != null) {
                    try {
                        filesystem.executeRaw(
                                sandboxRuntimeCtx,
                                "rm -rf /workspace/node_modules /workspace/dist /workspace/.skills-cache /workspace/uploads /tmp/dist.tar.gz /tmp/src.tar.gz",
                                CLEANUP_TIMEOUT_SECONDS);
                    } catch (Exception e) {
                        log.warn("Task 快照前清理工作区失败：convId={}, error={}", turnContext.conversationId(), e.getMessage());
                    }
                }
                filesystem.clearSandboxIfCurrent(sandbox);

                if (effectiveSkipSnapshot) {
                    log.warn("Task 轮次因超时/中断/停止结束，跳过工作区快照持久化并销毁容器：convId={}, turnId={}",
                            turnContext.conversationId(), turnContext.turnId());
                    if (acquireResult != null && acquireResult.isSelfManaged()) {
                        try {
                            sandbox.shutdown();
                        } catch (Exception e) {
                            log.warn("销毁中断沙箱容器失败：convId={}, error={}", turnContext.conversationId(), e.getMessage());
                        }
                    }
                } else if (sandboxManager != null && acquireResult != null) {
                    try {
                        sandboxManager.release(acquireResult);
                    } catch (Exception e) {
                        log.warn("释放沙箱容器失败：convId={}, error={}", turnContext.conversationId(), e.getMessage());
                    }
                    try {
                        sandboxManager.persistState(acquireResult, sandboxContext, sandboxRuntimeCtx);
                    } catch (Exception e) {
                        log.warn("持久化 Task 沙箱快照状态失败：convId={}, error={}", turnContext.conversationId(), e.getMessage());
                    }
                }

                if (acquireResult != null && acquireResult.getLease() != null) {
                    try {
                        acquireResult.getLease().close();
                    } catch (Exception e) {
                        log.warn("关闭沙箱租约失败：convId={}, error={}", turnContext.conversationId(), e.getMessage());
                    }
                }
            }
        } finally {
            if (userLockHandle != null) {
                try {
                    userLockHandle.close();
                } catch (Exception e) {
                    log.warn("释放用户沙箱并发锁失败：userId={}, error={}", turnContext.userId(), e.getMessage());
                }
            }
            ArtifactFileUtils.deleteDirectoryQuietly(hostWorkspaceScratch);
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void startInternal() {
        if (turnContext.stopRequested().get()) {
            throw new IllegalStateException("用户已停止任务");
        }
        turnContext.eventMapper().emitStatus(EventSourceEnum.MAIN, "正在获取任务沙箱配额…");
        this.userLockHandle = userSandboxLock.acquire(
                turnContext.userId(), () -> turnContext.stopRequested().get());

        try {
            SandboxContext sCtx = sandboxSpecFactory.createSandboxContext(SandboxProfileEnum.TASK);
            SessionSandboxStateStore stateStore = new SessionSandboxStateStore(
                    distributedStore.agentStateStore(), SANDBOX_OWNER_ID);
            SandboxManager manager = new SandboxManager(
                    sCtx.getClient(),
                    stateStore,
                    SANDBOX_OWNER_ID,
                    distributedStore.sandboxExecutionGuard());

            RuntimeContext rtCtx = RuntimeContext.builder()
                    .userId(turnContext.resolveAgentUserKey())
                    .sessionId(SandboxProfileEnum.TASK.deriveSessionId(turnContext.conversationId()))
                    .build();
            rtCtx.put(SandboxContext.class, sCtx);

            turnContext.eventMapper().emitStatus(EventSourceEnum.MAIN, "正在启动隔离执行沙箱…");
            SandboxAcquireResult acquired = manager.acquire(sCtx, rtCtx);
            Sandbox sb = acquired.getSandbox();
            sb.start();

            this.sandboxContext = sCtx;
            this.sandboxManager = manager;
            this.sandboxRuntimeCtx = rtCtx;
            this.acquireResult = acquired;
            this.sandbox = sb;
            this.filesystem.setSandbox(sb);
            this.started.set(true);

            stageInitialAssets(sb, rtCtx);
            detectExistingVueProject(rtCtx);
        } catch (Throwable t) {
            markSkipSnapshotIfInterrupted(t);
            throw (t instanceof RuntimeException re) ? re : new IllegalStateException("启动 Task 沙箱失败：" + t.getMessage(), t);
        }
    }

    private void stageInitialAssets(Sandbox sb, RuntimeContext rtCtx) {
        List<StdinDockerSandbox.UploadEntry> skillEntries = collectSkillsCacheEntries();
        if (!skillEntries.isEmpty()) {
            uploadEntriesToContainer(sb, rtCtx, skillEntries, ".skills-cache 技能资产");
        }

        List<ArtifactManager.StagedUploadFile> uploads = artifactManager
                .listStagedUploadFiles(turnContext.userId(), turnContext.conversationId(), turnContext.attachmentIds());
        if (!uploads.isEmpty()) {
            List<StdinDockerSandbox.UploadEntry> uploadEntries = uploads.stream()
                    .map(u -> new StdinDockerSandbox.UploadEntry("uploads/" + u.safeFilename(), u.bytes(), 0644))
                    .toList();
            uploadEntriesToContainer(sb, rtCtx, uploadEntries, "/workspace/uploads/ 用户附件");
        }
    }

    private List<StdinDockerSandbox.UploadEntry> collectSkillsCacheEntries() {
        Path hostSkillsDir = hostWorkspaceScratch.resolve(SKILLS_CACHE_DIR);
        if (!Files.isDirectory(hostSkillsDir)) {
            return List.of();
        }
        List<StdinDockerSandbox.UploadEntry> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(hostSkillsDir)) {
            stream.filter(Files::isRegularFile).forEach(file -> {
                try {
                    String posixRel = hostWorkspaceScratch.relativize(file).toString().replace('\\', '/');
                    byte[] bytes = Files.readAllBytes(file);
                    int mode = shouldBeExecutable(posixRel, bytes) ? StdinDockerSandbox.TAR_EXECUTABLE_MODE : 0644;
                    entries.add(new StdinDockerSandbox.UploadEntry(posixRel, bytes, mode));
                } catch (IOException e) {
                    log.warn("读取宿主机 Skill 缓存文件失败：file={}, error={}", file, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.warn("遍历宿主机 .skills-cache 失败：dir={}, error={}", hostSkillsDir, e.getMessage());
        }
        return entries;
    }

    private void uploadEntriesToContainer(
            Sandbox sb, RuntimeContext rtCtx, List<StdinDockerSandbox.UploadEntry> entries, String label) {
        try {
            if (sb instanceof StdinDockerSandbox stdinSandbox) {
                stdinSandbox.uploadFilesBatchWithModes(entries);
            } else {
                List<Map.Entry<String, byte[]>> rawList = entries.stream()
                        .map(e -> Map.entry("/workspace/" + e.path(), e.content()))
                        .toList();
                filesystem.uploadFiles(rtCtx, rawList);
            }
            log.info("已向 Task 沙箱灌入 {} 个 {}：convId={}", entries.size(), label, turnContext.conversationId());
        } catch (Exception e) {
            log.warn("向容器灌入 {} 失败：convId={}, error={}", label, turnContext.conversationId(), e.getMessage());
        }
    }

    private void detectExistingVueProject(RuntimeContext rtCtx) {
        try {
            ExecuteResponse resp = filesystem.executeRaw(
                    rtCtx,
                    "test -f /workspace/package.json && test -f /workspace/vite.config.ts && echo __VUE_PRESENT__ || true",
                    10);
            if (resp != null && resp.output() != null && resp.output().contains("__VUE_PRESENT__")) {
                vueProjectInitialized.set(true);
            }
        } catch (Exception ignored) {
            // 探测失败保持默认 false
        }
    }

    private static boolean shouldBeExecutable(String posixRelPath, byte[] bytes) {
        String lower = posixRelPath.toLowerCase(Locale.ROOT);
        if (lower.contains("/scripts/") || lower.endsWith(".sh")) {
            return true;
        }
        return bytes != null && bytes.length >= 2 && bytes[0] == '#' && bytes[1] == '!';
    }

    private static Path createTurnScratchDir(WebAgentProperties properties, Long turnId) {
        String configured = properties.getSkill().getCacheRootDir();
        Path baseDir = (configured != null && !configured.isBlank())
                ? Path.of(configured.trim())
                : Path.of(System.getProperty("java.io.tmpdir"), TASK_SCRATCH_DIR_NAME);
        String folderName = "turn-" + (turnId != null ? turnId : "adhoc") + "-" + UUID.randomUUID().toString().substring(0, 8);
        Path turnDir = baseDir.resolve(folderName);
        try {
            Files.createDirectories(turnDir);
            return turnDir;
        } catch (IOException e) {
            throw new IllegalStateException("创建 Task 单轮宿主机缓存目录失败: " + turnDir, e);
        }
    }

    private static boolean isInterruptedFailure(Throwable throwable) {
        if (Thread.currentThread().isInterrupted()) {
            return true;
        }
        Throwable cur = throwable;
        for (int depth = 0; cur != null && depth < 16; depth++) {
            if (cur instanceof InterruptedException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }
}
