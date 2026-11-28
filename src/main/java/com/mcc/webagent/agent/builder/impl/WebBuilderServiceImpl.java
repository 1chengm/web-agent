package com.mcc.webagent.agent.builder.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.builder.BuilderCircuitBreakerMiddleware;
import com.mcc.webagent.agent.builder.BuilderFilesystemTools;
import com.mcc.webagent.agent.builder.TurnBuildContext;
import com.mcc.webagent.agent.builder.VueScaffoldGuide;
import com.mcc.webagent.agent.builder.VueTemplateInitializer;
import com.mcc.webagent.agent.builder.WebBuilderService;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.sandbox.SandboxSpecFactory;
import com.mcc.webagent.agent.sandbox.UserSandboxLock;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SandboxProfileEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.DistValidationDTO;
import com.mcc.webagent.model.dto.StagePreviewDTO;
import com.mcc.webagent.model.dto.StagePreviewResultDTO;
import com.mcc.webagent.service.PublishService;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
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
public class WebBuilderServiceImpl implements WebBuilderService {

    private static final Logger logger = LoggerFactory.getLogger(WebBuilderServiceImpl.class);
    private static final int EVICTION_MAX_RESULT_CHARS = 12_000;
    private static final int EVICTION_PREVIEW_CHARS = 4_000;
    private static final int PACK_TIMEOUT_SECONDS = 60;
    private static final int CLEANUP_TIMEOUT_SECONDS = 30;
    static final String BUILDER_SYSTEM_PROMPT = """
            你是一名精通 Vue 3 + Vite + Tailwind CSS + TypeScript 的前端开发专家，运行在隔离的 Linux Docker 沙箱 /workspace 目录中。
            /workspace 已预置完整可构建的 Vue 3 工程骨架与离线 pnpm Store，下方【固定 Vue 3 工程骨架】是唯一可信基线。
            """
            + VueScaffoldGuide.GUIDE
            + """

            五、可视化点选定向编辑规则（当任务包含 <selected_elements> 时必须严格遵守）：
            1. 若 <selected_elements> 已给出精确的 `filePath:line` 源码定位，请直接 `read_file` 并 `edit_file` 修改目标文件，无需先执行全局 `grep_files` 盲搜。
            2. 若同时提供了组件内部 `filePath` 与父调用点 `ownerFilePath`（`owner_callsite`），请先判别用户意图：若仅改当前这一处实例的文案/属性/外观（例如仅改某一张卡片的标题、价格或外部样式），优先修改 `ownerFilePath` 中的调用点传参/class/slot；若改整个公共组件的通用结构或所有实例共享行为，再修改组件 `filePath` 内部实现。
            3. 若目标行位于 `v-for` 循环模板内，请务必结合 `textSnippet` 定位同一组件 `<script setup>`、`src/data/*.ts` 或父组件传入的底层数据源数组，优先修改对应数据项而非误改循环骨架导致全部条目被覆盖。
            4. 严禁修改无关页面区块或删除 `vite.config.ts` 中的 `waSourceTaggerPlugin()`。

            输出要求：
            1. 界面需完整美观、交互流畅、响应式布局，视觉层次与配色契合用户主题要求。
            2. 结束前必须执行 `pnpm run build` 并确认退出码为 0 且生成 `dist/index.html`。
            3. 最后用简洁中文总结新增/修改的文件与页面核心区块，确认构建成功。
            """;

    private final WebAgentProperties properties;
    private final ModelFactory modelFactory;
    private final SandboxSpecFactory sandboxSpecFactory;
    private final UserSandboxLock userSandboxLock;
    private final VueTemplateInitializer templateInitializer;
    private final PublishService publishService;
    private final DistributedStore distributedStore;
    private final ObjectMapper jackson2;

    /**
     * 打包下载的产物与源码归档字节对。
     */
    private record ArchivedOutput(byte[] distTarGz, byte[] srcTarGz) {
    }

    @Autowired
    public WebBuilderServiceImpl(
            WebAgentProperties properties,
            ModelFactory modelFactory,
            SandboxSpecFactory sandboxSpecFactory,
            UserSandboxLock userSandboxLock,
            VueTemplateInitializer templateInitializer,
            PublishService publishService,
            ObjectProvider<DistributedStore> distributedStoreProvider,
            @Qualifier("jackson2ObjectMapper") ObjectMapper jackson2) {
        this(
                properties,
                modelFactory,
                sandboxSpecFactory,
                userSandboxLock,
                templateInitializer,
                publishService,
                distributedStoreProvider.getIfAvailable(),
                jackson2);
    }

    public WebBuilderServiceImpl(
            WebAgentProperties properties,
            ModelFactory modelFactory,
            SandboxSpecFactory sandboxSpecFactory,
            UserSandboxLock userSandboxLock,
            VueTemplateInitializer templateInitializer,
            PublishService publishService,
            DistributedStore distributedStore,
            ObjectMapper jackson2) {
        this.properties = properties;
        this.modelFactory = modelFactory;
        this.sandboxSpecFactory = sandboxSpecFactory;
        this.userSandboxLock = userSandboxLock;
        this.templateInitializer = templateInitializer;
        this.publishService = publishService;
        this.distributedStore = distributedStore;
        this.jackson2 = jackson2;
    }

    @Override
    public String buildAndStage(TurnBuildContext ctx, String instruction, String title) {
        if (distributedStore == null) {
            throw new IllegalStateException("DistributedStore 不可用，无法执行沙箱构建");
        }
        ctx.getEventMapper().emitStatus(EventSourceEnum.WEB_BUILDER, "正在获取构建沙箱配额…");

        try (UserSandboxLock.LockHandle ignoredLock = userSandboxLock.acquire(ctx.getUserId(), ctx::isStopRequested)) {
            return runInsideSandbox(ctx, instruction, title);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.warn("构建轮次被中断，siteId={}, turnId={}", ctx.getSiteId(), ctx.getTurnId());
            emitFailedArtifact(ctx, title, "构建被中断（可能是工具执行超时或用户停止）");
            return toJson(Map.of(
                    "success", Boolean.FALSE,
                    "error", "构建被中断（可能是工具执行超时或用户停止），请重试"));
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
            logger.error("构建沙箱执行失败，siteId={}, turnId={}, error={}",
                    ctx.getSiteId(), ctx.getTurnId(), e.getMessage(), e);
            emitFailedArtifact(ctx, title, e.getMessage());
            return toJson(Map.of(
                    "success", Boolean.FALSE,
                    "error", e.getMessage() != null ? e.getMessage() : "Build failed"));
        }
    }

    private String runInsideSandbox(TurnBuildContext ctx, String instruction, String title) throws Exception {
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

        try {
            PinnedSandboxFilesystem.markSandboxAcquired(sandbox);
            sandbox.start();
            pinnedFs = new PinnedSandboxFilesystem(sandbox);

            ctx.getEventMapper().emitStatus(EventSourceEnum.WEB_BUILDER, "正在初始化 Vue 项目模板与离线依赖…");
            templateInitializer.ensureInitialized(pinnedFs, builderCtx);
            if (ctx.isStopRequested()) {
                return toJson(Map.of("success", Boolean.FALSE, "error", "用户已停止构建"));
            }

            return executeBuildAndStageInsideContainer(ctx, pinnedFs, builderCtx, instruction, title);
        } finally {
            releaseAndPersistSandbox(ctx, pinnedFs, sandbox, acquireResult, sandboxManager, sandboxContext, builderCtx);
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
                .middleware(new BuilderCircuitBreakerMiddleware(EventSourceEnum.WEB_BUILDER, true))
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

    private void releaseAndPersistSandbox(
            TurnBuildContext ctx,
            PinnedSandboxFilesystem pinnedFs,
            Sandbox sandbox,
            SandboxAcquireResult acquireResult,
            SandboxManager sandboxManager,
            SandboxContext sandboxContext,
            RuntimeContext builderCtx) {
        if (pinnedFs != null) {
            try {
                // 清理 node_modules 与 dist，确保快照体积始终小于 1MB
                pinnedFs.execute(builderCtx,
                        "rm -rf /workspace/node_modules /workspace/dist /tmp/dist.tar.gz /tmp/src.tar.gz",
                        CLEANUP_TIMEOUT_SECONDS);
            } catch (Exception e) {
                logger.warn("快照前清理工作区失败，siteId={}, error={}", ctx.getSiteId(), e.getMessage());
            }
            pinnedFs.clearSandboxIfCurrent(sandbox);
        }
        if (acquireResult.isSelfManaged()) {
            PinnedSandboxFilesystem.markSandboxReleased(sandbox);
        }
        try {
            sandboxManager.release(acquireResult);
        } catch (Exception e) {
            logger.warn("释放沙箱容器失败，siteId={}, error={}", ctx.getSiteId(), e.getMessage());
        }
        try {
            sandboxManager.persistState(acquireResult, sandboxContext, builderCtx);
        } catch (Exception e) {
            logger.warn("持久化沙箱快照状态失败，siteId={}, error={}", ctx.getSiteId(), e.getMessage());
        }
        try {
            if (acquireResult.getLease() != null) {
                acquireResult.getLease().close();
            }
        } catch (Exception e) {
            logger.warn("关闭沙箱租约失败，siteId={}, error={}", ctx.getSiteId(), e.getMessage());
        }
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
        try {
            return jackson2.writeValueAsString(map);
        } catch (Exception e) {
            return "{\"success\":false,\"error\":\"Serialization failure\"}";
        }
    }
}
