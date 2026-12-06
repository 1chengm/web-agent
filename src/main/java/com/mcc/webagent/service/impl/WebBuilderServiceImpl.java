package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.builder.BuilderFilesystemTools;
import com.mcc.webagent.agent.builder.VueTemplateInitializer;
import com.mcc.webagent.agent.context.TurnBuildContext;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.middleware.BuilderCircuitBreakerMiddleware;
import com.mcc.webagent.agent.middleware.ToolArgsCaptureMiddleware;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.sandbox.SandboxSpecFactory;
import com.mcc.webagent.agent.sandbox.UserSandboxLock;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SandboxProfileEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.DistValidationDTO;
import com.mcc.webagent.model.dto.StagePreviewDTO;
import com.mcc.webagent.model.dto.StagePreviewResultDTO;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.service.WebBuilderService;
import io.agentscope.core.agent.AgentRun;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentEventType;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileDownloadResponse;
import io.agentscope.harness.agent.filesystem.sandbox.PinnedSandboxFilesystem;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.SandboxManager;
import io.agentscope.harness.agent.sandbox.SessionSandboxStateStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runtime B（{@code web-builder}）构建服务实现。
 * 显式管控 {@link SandboxManager} 与 {@link PinnedSandboxFilesystem} 生命周期，
 * 在容器退出前确定性执行产物提取、{@link PublishService#stagePreview} 预览发布及 {@code <1MB} 快照清理。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class WebBuilderServiceImpl implements WebBuilderService {

    private static final int EVICTION_MAX_RESULT_CHARS = 12_000;
    private static final int EVICTION_PREVIEW_CHARS = 4_000;
    private static final int PACK_TIMEOUT_SECONDS = 60;
    private static final int CLEANUP_TIMEOUT_SECONDS = 30;
    static final String BUILDER_SYSTEM_PROMPT = AgentPromptConstant.BUILDER_SYSTEM_PROMPT;

    private final WebAgentProperties properties;
    private final ModelFactory modelFactory;
    private final SandboxSpecFactory sandboxSpecFactory;
    private final UserSandboxLock userSandboxLock;
    private final VueTemplateInitializer templateInitializer;
    private final PublishService publishService;
    private final ObjectProvider<DistributedStore> distributedStoreProvider;

    /**
     * 打包下载的产物与源码归档字节对。
     */
    private record ArchivedOutput(byte[] distTarGz, byte[] srcTarGz) {
    }

    @Override
    public String buildAndStage(TurnBuildContext ctx, String instruction, String title) {
        DistributedStore distributedStore = distributedStoreProvider != null
                ? distributedStoreProvider.getIfAvailable()
                : null;
        if (distributedStore == null) {
            throw new IllegalStateException("DistributedStore 不可用，无法执行沙箱构建");
        }
        ctx.getEventMapper().emitStatus(EventSourceEnum.WEB_BUILDER, "正在获取构建沙箱配额…");

        try (UserSandboxLock.LockHandle ignoredLock = userSandboxLock.acquire(ctx.getUserId(), ctx::isStopRequested)) {
            return runInsideSandbox(ctx, instruction, title, distributedStore);
        } catch (BusinessException be) {
            emitFailedArtifact(ctx, title, be.getMessage());
            if (be.getErrorCode() == ErrorCodeEnum.SITE_DIST_INVALID && !be.getDetails().isEmpty()) {
                return toJson(Map.of(
                        "success", Boolean.FALSE,
                        "error", be.getMessage(),
                        "validationErrors", be.getDetails()));
            }
            return toJson(Map.of(
                    "success", Boolean.FALSE,
                    "error", be.getMessage() != null ? be.getMessage() : "Build failed"));
        } catch (Exception e) {
            if (isInterruptedFailure(e)) {
                Thread.currentThread().interrupt();
                log.warn("构建轮次被中断，siteId={}, turnId={}", ctx.getSiteId(), ctx.getTurnId());
                emitFailedArtifact(ctx, title, "构建被中断（可能是工具执行超时或用户停止）");
                return toJson(Map.of(
                        "success", Boolean.FALSE,
                        "error", "构建被中断（可能是工具执行超时或用户停止），请重试"));
            }
            log.error("构建沙箱执行失败，siteId={}, turnId={}, error={}",
                    ctx.getSiteId(), ctx.getTurnId(), e.getMessage(), e);
            emitFailedArtifact(ctx, title, e.getMessage());
            return toJson(Map.of(
                    "success", Boolean.FALSE,
                    "error", e.getMessage() != null ? e.getMessage() : "Build failed"));
        }
    }

    private String runInsideSandbox(
            TurnBuildContext ctx, String instruction, String title, DistributedStore distributedStore) throws Exception {
        String builderId = EventSourceEnum.WEB_BUILDER.getCode();
        SandboxContext sandboxContext = sandboxSpecFactory.createSandboxContext(SandboxProfileEnum.WEB_APP);
        SessionSandboxStateStore stateStore = new SessionSandboxStateStore(
                distributedStore.agentStateStore(), builderId);
        SandboxManager sandboxManager = new SandboxManager(
                sandboxContext.getClient(),
                stateStore,
                builderId,
                distributedStore.sandboxExecutionGuard());

        RuntimeContext builderCtx = buildRuntimeContext(ctx, sandboxContext);
        ctx.getEventMapper().emitStatus(EventSourceEnum.WEB_BUILDER, "正在启动构建沙箱…");

        SandboxAcquireResult acquireResult = sandboxManager.acquire(sandboxContext, builderCtx);
        Sandbox sandbox = acquireResult.getSandbox();
        PinnedSandboxFilesystem pinnedFs = null;
        boolean skipSnapshot = false;

        try {
            PinnedSandboxFilesystem.markSandboxAcquired(sandbox);
            sandbox.start();
            pinnedFs = new PinnedSandboxFilesystem(sandbox);

            ctx.getEventMapper().emitStatus(EventSourceEnum.WEB_BUILDER, "正在初始化 Vue 项目模板与离线依赖…");
            templateInitializer.ensureInitialized(pinnedFs, builderCtx);
            if (ctx.isStopRequested()) {
                skipSnapshot = true;
                return toJson(Map.of("success", Boolean.FALSE, "error", "用户已停止构建"));
            }

            String outcome = executeBuildAndStageInsideContainer(ctx, pinnedFs, builderCtx, instruction, title);
            if (ctx.isStopRequested()) {
                skipSnapshot = true;
            }
            return outcome;
        } catch (Throwable t) {
            if (ctx.isStopRequested() || isInterruptedFailure(t)) {
                skipSnapshot = true;
            }
            throw t;
        } finally {
            releaseAndPersistSandbox(
                    ctx, pinnedFs, sandbox, acquireResult, sandboxManager, sandboxContext, builderCtx, skipSnapshot);
        }
    }

    private String executeBuildAndStageInsideContainer(
            TurnBuildContext ctx,
            PinnedSandboxFilesystem pinnedFs,
            RuntimeContext builderCtx,
            String instruction,
            String title) throws Exception {

        AgentEventMapper mapper = ctx.getEventMapper();
        mapper.emitStatus(EventSourceEnum.WEB_BUILDER, "正在编写代码并构建应用…");
        Path localScratch = Path.of(System.getProperty("java.io.tmpdir"), "web-agent-builder-scratch");
        Files.createDirectories(localScratch);

        try (HarnessAgent builderAgent = createBuilderAgent(localScratch, pinnedFs)) {
            String builderPrompt = buildBuilderTaskPrompt(instruction, ctx.getSelectedElementsContext());
            String builderSummary = executeBuilderPass(builderAgent, builderCtx, ctx, builderPrompt);
            if (ctx.isStopRequested()) {
                return toJson(Map.of("success", Boolean.FALSE, "error", "用户已停止构建"));
            }

            ensureDistBuilt(pinnedFs, builderCtx);
            ArchivedOutput archived = packageAndDownload(pinnedFs, builderCtx);
            DistValidationDTO validation = publishService.validateDistArchive(archived.distTarGz());

            // 校验不通过时在同一容器内自动自修复 1 轮，避免二次冷启
            if (!validation.isValid() && !ctx.isStopRequested()) {
                mapper.emitStatus(EventSourceEnum.WEB_BUILDER, "产物安全/路径校验未通过，正在自动修复…");
                builderSummary = executeBuilderPass(builderAgent, builderCtx, ctx, buildFixPrompt(validation.getErrors()));
                if (!ctx.isStopRequested()) {
                    ensureDistBuilt(pinnedFs, builderCtx);
                    archived = packageAndDownload(pinnedFs, builderCtx);
                }
            }

            if (ctx.isStopRequested()) {
                return toJson(Map.of("success", Boolean.FALSE, "error", "用户已停止构建"));
            }
            return stageAndNotify(ctx, title, archived, builderSummary);
        }
    }

    private HarnessAgent createBuilderAgent(Path localScratch, PinnedSandboxFilesystem pinnedFs) {
        String builderId = EventSourceEnum.WEB_BUILDER.getCode();
        return HarnessAgent.builder()
                .agentId(builderId)
                .name(builderId)
                .workspace(localScratch)
                .model(modelFactory.getModel(ModelSlotEnum.BUILDER))
                .sysPrompt(BUILDER_SYSTEM_PROMPT)
                .abstractFilesystem(pinnedFs)
                // 禁用内置禁止覆写的 FilesystemTool，替换为支持覆写与批量写的构建器专用文件工具集；
                // ShellExecuteTool（execute）不受此开关影响，仍由框架自动注册。
                .disableFilesystemTools()
                .toolkit(BuilderFilesystemTools.createToolkit(pinnedFs))
                .maxIters(properties.getSandbox().getMaxIters())
                .checkRunning(false)
                .disableMemoryHooks()
                .disableMemoryTools()
                .disableWebTools()
                .disableSubagents()
                .disableDynamicSubagents()
                .disableDynamicSkills()
                .disableDefaultWorkspaceSkills()
                .disableSessionPersistence()
                .disableTranscript()
                .disableWorkspaceContext()
                .toolResultEviction(ToolResultEvictionConfig.builder()
                        .maxResultChars(EVICTION_MAX_RESULT_CHARS)
                        .previewChars(EVICTION_PREVIEW_CHARS)
                        .build())
                .permissionContext(PermissionContextState.builder()
                        .mode(PermissionMode.BYPASS)
                        .build())
                // 单次构建常在 5 分钟以上（pnpm install + 多轮读写 + pnpm build），
                // 默认 PT5M 工具超时会把正常构建判为失败，这里显式放宽。
                .toolExecutionConfig(ExecutionConfig.builder()
                        .timeout(Duration.ofSeconds(properties.getSandbox().getBuildToolTimeoutSeconds()))
                        .build())
                .middleware(new ToolArgsCaptureMiddleware(EventSourceEnum.WEB_BUILDER))
                .middleware(new BuilderCircuitBreakerMiddleware(EventSourceEnum.WEB_BUILDER))
                .build();
    }

    private String stageAndNotify(
            TurnBuildContext ctx,
            String title,
            ArchivedOutput archived,
            String builderSummary) {

        AgentEventMapper mapper = ctx.getEventMapper();
        mapper.emitStatus(EventSourceEnum.WEB_BUILDER, "正在校验产物并生成不可变预览版本…");
        StagePreviewDTO previewDTO = StagePreviewDTO.builder()
                .userId(ctx.getUserId())
                .siteId(ctx.getSiteId())
                .conversationId(ctx.getConversationId())
                .turnId(ctx.getTurnId())
                .title(title)
                .distTarGz(archived.distTarGz())
                .srcTarGz(archived.srcTarGz())
                .build();
        StagePreviewResultDTO staged = publishService.stagePreview(previewDTO);

        Map<String, Object> meta = new LinkedHashMap<>(4);
        meta.put("siteId", staged.getSiteId());
        meta.put("canPublish", Boolean.TRUE);
        meta.put("fileCount", staged.getFileCount());

        mapper.emitArtifactUpdate(
                staged.getArtifactId(),
                ArtifactKindEnum.WEB_APP,
                ArtifactStatusEnum.READY,
                staged.getTitle(),
                staged.getSiteId(),
                staged.getVersion(),
                staged.getPreviewUrl(),
                null,
                meta);

        Map<String, Object> result = new LinkedHashMap<>(8);
        result.put("success", Boolean.TRUE);
        result.put("siteId", staged.getSiteId());
        result.put("version", staged.getVersion());
        result.put("artifactId", staged.getArtifactId());
        result.put("previewUrl", staged.getPreviewUrl());
        result.put("title", staged.getTitle());
        result.put("summary", builderSummary != null && !builderSummary.isBlank()
                ? builderSummary
                : "应用已构建完成并生成预览版本 v" + staged.getVersion());
        return toJson(result);
    }

    private String executeBuilderPass(
            HarnessAgent builderAgent,
            RuntimeContext builderCtx,
            TurnBuildContext turnCtx,
            String prompt) {

        Msg userMsg = Msg.builder()
                .role(MsgRole.USER)
                .textContent(prompt)
                .build();

        AgentRun<AgentEvent> subRun = builderAgent.prepareRun(List.of(userMsg), builderCtx);
        turnCtx.setActiveSubRun(subRun);
        StringBuilder finalText = new StringBuilder();
        try {
            subRun.stream()
                    .doOnNext(event -> {
                        if (turnCtx.isStopRequested()) {
                            subRun.interrupt();
                            return;
                        }
                        if (event.getType() == AgentEventType.TEXT_BLOCK_DELTA
                                && event instanceof TextBlockDeltaEvent tde
                                && tde.getDelta() != null) {
                            finalText.append(tde.getDelta());
                            turnCtx.getEventMapper().emitThinkingDelta(EventSourceEnum.WEB_BUILDER, tde.getDelta());
                        } else {
                            turnCtx.getEventMapper().handleAgentEvent(
                                    event, EventSourceEnum.WEB_BUILDER, ModelSlotEnum.BUILDER);
                        }
                    })
                    .blockLast();
        } finally {
            turnCtx.clearActiveSubRun(subRun);
        }
        return finalText.toString().trim();
    }

    private void ensureDistBuilt(PinnedSandboxFilesystem fs, RuntimeContext ctx) {
        String cmd = """
                set -e
                cd /workspace
                if [ ! -f /workspace/dist/index.html ]; then
                  pnpm run build
                fi
                test -f /workspace/dist/index.html
                """;
        ExecuteResponse resp = fs.execute(ctx, cmd, properties.getSandbox().getExecTimeoutSeconds());
        if (resp == null || !resp.isSuccess()) {
            String output = resp != null ? resp.output() : "null response";
            throw new IllegalStateException("构建未产出 /workspace/dist/index.html：" + output);
        }
    }

    private ArchivedOutput packageAndDownload(PinnedSandboxFilesystem fs, RuntimeContext ctx) {
        String packCmd = """
                set -e
                rm -f /tmp/dist.tar.gz /tmp/src.tar.gz
                tar -czf /tmp/dist.tar.gz -C /workspace/dist .
                tar -czf /tmp/src.tar.gz \
                  --exclude='./node_modules' --exclude='node_modules' \
                  --exclude='./dist' --exclude='dist' \
                  --exclude='./.git' --exclude='.git' \
                  --exclude='./.env' --exclude='.env' \
                  --exclude='./.env.*' --exclude='.env.*' \
                  -C /workspace .
                """;
        ExecuteResponse packResp = fs.execute(ctx, packCmd, PACK_TIMEOUT_SECONDS);
        if (packResp == null || !packResp.isSuccess()) {
            throw new IllegalStateException("打包构建产物失败：" + (packResp != null ? packResp.output() : "null"));
        }

        List<FileDownloadResponse> downloads = fs.downloadFiles(
                ctx, List.of("/tmp/dist.tar.gz", "/tmp/src.tar.gz"));
        if (downloads == null || downloads.size() < 2) {
            throw new IllegalStateException("从沙箱下载归档文件失败");
        }
        FileDownloadResponse distResp = downloads.get(0);
        FileDownloadResponse srcResp = downloads.get(1);
        if (!distResp.isSuccess() || distResp.content() == null) {
            throw new IllegalStateException("下载 dist.tar.gz 失败：" + distResp.error());
        }
        byte[] srcBytes = (srcResp.isSuccess() && srcResp.content() != null) ? srcResp.content() : new byte[0];
        return new ArchivedOutput(distResp.content(), srcBytes);
    }

    void releaseAndPersistSandbox(
            TurnBuildContext ctx,
            PinnedSandboxFilesystem pinnedFs,
            Sandbox sandbox,
            SandboxAcquireResult acquireResult,
            SandboxManager sandboxManager,
            SandboxContext sandboxContext,
            RuntimeContext builderCtx,
            boolean skipSnapshot) {
        // 暂存并清除当前线程中断标志，确保清理命令、docker stop/rm 与租约关闭不被立即 InterruptedException 跳过；
        // 收尾完成后再恢复原中断标志，不吞掉上层中断语义。
        boolean wasInterrupted = Thread.interrupted();
        boolean effectiveSkipSnapshot = skipSnapshot || wasInterrupted;
        try {
            if (!effectiveSkipSnapshot && pinnedFs != null) {
                try {
                    // 清理 node_modules 与 dist，确保快照体积始终小于 1MB
                    pinnedFs.execute(builderCtx,
                            "rm -rf /workspace/node_modules /workspace/dist /tmp/dist.tar.gz /tmp/src.tar.gz",
                            CLEANUP_TIMEOUT_SECONDS);
                } catch (Exception e) {
                    log.warn("快照前清理工作区失败，siteId={}, error={}", ctx.getSiteId(), e.getMessage());
                }
            }
            if (pinnedFs != null) {
                pinnedFs.clearSandboxIfCurrent(sandbox);
            }
            if (acquireResult != null && acquireResult.isSelfManaged()) {
                PinnedSandboxFilesystem.markSandboxReleased(sandbox);
            }

            if (effectiveSkipSnapshot) {
                log.warn("构建因超时/中断/停止结束，跳过工作区快照持久化，直接销毁沙箱容器：siteId={}, turnId={}",
                        ctx.getSiteId(), ctx.getTurnId());
                if (acquireResult != null && acquireResult.isSelfManaged() && sandbox != null) {
                    try {
                        sandbox.shutdown();
                    } catch (Exception e) {
                        log.warn("销毁中断沙箱容器失败，siteId={}, error={}", ctx.getSiteId(), e.getMessage());
                    }
                }
            } else {
                try {
                    sandboxManager.release(acquireResult);
                } catch (Exception e) {
                    log.warn("释放沙箱容器失败，siteId={}, error={}", ctx.getSiteId(), e.getMessage());
                }
                try {
                    sandboxManager.persistState(acquireResult, sandboxContext, builderCtx);
                } catch (Exception e) {
                    log.warn("持久化沙箱快照状态失败，siteId={}, error={}", ctx.getSiteId(), e.getMessage());
                }
            }

            try {
                if (acquireResult != null && acquireResult.getLease() != null) {
                    acquireResult.getLease().close();
                }
            } catch (Exception e) {
                log.warn("关闭沙箱租约失败，siteId={}, error={}", ctx.getSiteId(), e.getMessage());
            }
        } finally {
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 判断异常链是否包含 {@link InterruptedException}（覆盖 Reactor {@code Exceptions.propagate} 包装场景）
     * 或当前线程已被置中断标志。
     */
    static boolean isInterruptedFailure(Throwable throwable) {
        if (Thread.currentThread().isInterrupted()) {
            return true;
        }
        Throwable cur = throwable;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof InterruptedException) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    private RuntimeContext buildRuntimeContext(TurnBuildContext ctx, SandboxContext sandboxContext) {
        String derivedSessionId = SandboxProfileEnum.WEB_APP.deriveSessionId(ctx.getSiteId());
        RuntimeContext builderCtx = RuntimeContext.builder()
                .userId(String.valueOf(ctx.getUserId()))
                .sessionId(derivedSessionId)
                .build();
        builderCtx.put(AgentEventMapper.class, ctx.getEventMapper());
        builderCtx.put(SandboxContext.class, sandboxContext);
        return builderCtx;
    }

    private void emitFailedArtifact(TurnBuildContext ctx, String title, String errorMsg) {
        Map<String, Object> meta = new LinkedHashMap<>(4);
        meta.put("siteId", ctx.getSiteId());
        meta.put("canPublish", Boolean.FALSE);
        if (errorMsg != null) {
            meta.put("error", errorMsg);
        }
        ctx.getEventMapper().emitArtifactUpdate(
                0L,
                ArtifactKindEnum.WEB_APP,
                ArtifactStatusEnum.FAILED,
                title != null && !title.isBlank() ? title : "构建失败",
                ctx.getSiteId(),
                null,
                null,
                null,
                meta);
    }

    /**
     * 拼装传给 Builder Sub-Agent 的最终任务输入：若携带安全提取的 {@code <selected_elements>} 上下文且未重复包含则自动追加。
     */
    public static String buildBuilderTaskPrompt(String instruction, String selectedElementsContext) {
        String base = instruction != null ? instruction.trim() : "";
        if (selectedElementsContext == null || selectedElementsContext.isBlank()) {
            return base;
        }
        if (base.contains("<selected_elements>")) {
            return base;
        }
        return base + "\n\n" + selectedElementsContext;
    }

    /**
     * 返回构建器系统提示词（供单测校验规则完整性）。
     */
    public static String builderSystemPrompt() {
        return BUILDER_SYSTEM_PROMPT;
    }

    private static String buildFixPrompt(List<String> errors) {
        return "上一次构建未通过产物安全/路径校验，错误列表如下：\n- "
                + String.join("\n- ", errors)
                + "\n\n请立即修复上述全部问题（移除外链 CDN script、移除 .env 文件、确保 vite.config.ts 使用 base: './'），并重新执行 `pnpm run build`。";
    }

    private String toJson(Map<String, Object> map) {
        return JsonUtils.toJsonOrFallback(map, "{\"success\":false,\"error\":\"Serialization failure\"}");
    }
}
