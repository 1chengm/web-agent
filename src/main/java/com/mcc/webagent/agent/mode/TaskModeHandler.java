package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.middleware.SandboxUploadStagingMiddleware;
import com.mcc.webagent.agent.middleware.TaskBudgetGuardMiddleware;
import com.mcc.webagent.agent.middleware.TaskCircuitBreakerMiddleware;
import com.mcc.webagent.agent.sandbox.SandboxSlotQuota;
import com.mcc.webagent.agent.tool.BatchWriteFilesTool;
import com.mcc.webagent.agent.tool.InitWebAppTool;
import com.mcc.webagent.agent.tool.PublishWorkspaceFilesTool;
import com.mcc.webagent.agent.tool.RunCodeTool;
import com.mcc.webagent.agent.tool.StageWebPreviewTool;
import com.mcc.webagent.agent.tool.WebFetchAgentTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.service.VisualSelectionService;
import com.mcc.webagent.strategy.sandbox.SandboxProviderExecutor;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import io.agentscope.harness.agent.tools.ToolsConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Consumer;

/**
 * 通用 Task 工作模式（{@code task}）策略处理器（对齐 {@link ChatModeHandler} / {@link PptModeHandler}）：
 * 仅负责当轮输入上下文拼装、沙箱并发配额抢占与 {@link HarnessRunSpec} 声明，
 * 实例缓存、沙箱文件系统注入与流式执行全部委托给 {@link HarnessAgentExecutor} 与框架原生生命周期。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Component
@RequiredArgsConstructor
public class TaskModeHandler implements AgentModeHandler {

    static final String PROFILE_DM = "dm";
    static final String PROFILE_GROUP = "group";
    static final String DENIED_NATIVE_TOOL = "write_file";

    /**
     * 单条工具输出溢写落盘阈值（1M 上下文基准，2× 覆盖 {@code web_fetch} 24K 上限且防 100KB+ 日志污染上下文）。
     */
    static final int EVICTION_MAX_RESULT_CHARS = 50_000;
    static final int EVICTION_PREVIEW_CHARS = 8_000;

    private final WebAgentProperties properties;
    private final HarnessAgentExecutor harnessAgentExecutor;
    private final AgentSkillRepository skillRepository;
    private final SandboxProviderExecutor sandboxProviderExecutor;
    private final SandboxSlotQuota sandboxSlotQuota;
    private final SandboxUploadStagingMiddleware uploadStagingMiddleware;
    private final VisualSelectionService visualSelectionService;
    private final ArtifactManager artifactManager;

    private final BatchWriteFilesTool batchWriteFilesTool;
    private final InitWebAppTool initWebAppTool;
    private final StageWebPreviewTool stageWebPreviewTool;
    private final PublishWorkspaceFilesTool publishWorkspaceFilesTool;
    private final WebFetchAgentTool webFetchAgentTool;
    private final RunCodeTool runCodeTool;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.TASK;
    }

    @Override
    public ModelSlotEnum primaryModelSlot() {
        return ModelSlotEnum.TASK;
    }

    /**
     * 拼装包含按需 Vue 迭代提示、可选 {@code <selected_elements>} 与 {@code <uploaded_files>} 上下文的当轮输入（不污染已落盘的用户消息）。
     */
    public String buildEffectiveUserPrompt(
            TurnExecutionContext ctx, String selectedElementsContext, List<String> uploadedPaths) {
        StringBuilder sb = new StringBuilder(256);
        boolean hasSelection = selectedElementsContext != null && !selectedElementsContext.isBlank();
        if (ctx.sourceChannel() != ChannelTypeEnum.WEB) {
            sb.append(AgentPromptConstant.TASK_IM_OUTPUT_GUIDE).append("\n\n");
        }
        if (ctx.siteId() != null || hasSelection) {
            sb.append(AgentPromptConstant.VUE_VISUAL_EDIT_GUIDE).append("\n\n");
        }
        if (hasSelection) {
            sb.append(selectedElementsContext.trim()).append("\n\n");
        }
        if (uploadedPaths != null && !uploadedPaths.isEmpty()) {
            sb.append("<uploaded_files>\n");
            sb.append("当前会话已上传如下输入文件（只读保护，请将处理结果写到 output/ 等工作目录），容器启动后可直接读取：\n");
            for (String p : uploadedPaths) {
                sb.append("- ").append(p).append('\n');
            }
            sb.append("</uploaded_files>\n\n");
        }
        sb.append(ctx.buildPrefixedUserContent());
        return sb.toString();
    }

    @Override
    public void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady) {
        String selectedElementsContext = ctx.siteId() != null
                ? visualSelectionService.buildWebElementsContext(ctx.userId(), ctx.siteId(), ctx.selections())
                : "";
        List<String> uploadTargetPaths = artifactManager.listUploadTargetPaths(
                ctx.userId(), ctx.conversationId(), ctx.attachmentIds());
        String effectiveInput = buildEffectiveUserPrompt(ctx, selectedElementsContext, uploadTargetPaths);

        HarnessRunSpec runSpec = buildRunSpec(ctx.disableLongTermMemory(), effectiveInput);
        String activeProvider = sandboxProviderExecutor.resolveStrategy().provider();
        try (SandboxSlotQuota.SlotHandle ignored = sandboxSlotQuota.acquire(
                activeProvider, sandboxProviderExecutor.resolveMaxConcurrent())) {
            harnessAgentExecutor.execute(ctx, runSpec, onHandleReady);
        }
    }

    HarnessRunSpec buildRunSpec(boolean disableLongTermMemory, String effectiveInput) {
        return HarnessRunSpec.builder()
                .mode(mode())
                .profileKey(disableLongTermMemory ? PROFILE_GROUP : PROFILE_DM)
                .primaryModelSlot(primaryModelSlot())
                .systemPrompt(buildTaskSystemPrompt())
                .maxIters(properties.getSandbox().getMaxIters())
                .disableLongTermMemory(disableLongTermMemory)
                .toolkitSupplier(this::createToolkit)
                .builderCustomizer(builder -> configureTaskAgentBuilder(builder, !disableLongTermMemory))
                .effectiveUserInput(effectiveInput)
                .build();
    }

    String buildTaskSystemPrompt() {
        String envGuide = sandboxProviderExecutor != null ? sandboxProviderExecutor.resolveEnvironmentGuide() : "";
        if (envGuide == null || envGuide.isBlank()) {
            return AgentPromptConstant.TASK_SYSTEM_PROMPT;
        }
        return AgentPromptConstant.TASK_SYSTEM_PROMPT + "\n" + envGuide.trim() + "\n";
    }

    private void configureTaskAgentBuilder(HarnessAgent.Builder builder, boolean enableLongTermMemory) {
        ToolsConfig toolsConfig = new ToolsConfig();
        toolsConfig.setDeny(List.of(DENIED_NATIVE_TOOL));

        builder.filesystem(sandboxProviderExecutor.resolveSpec())
                .skillRepository(skillRepository)
                .toolsConfig(toolsConfig)
                .toolResultEviction(ToolResultEvictionConfig.builder()
                        .maxResultChars(EVICTION_MAX_RESULT_CHARS)
                        .previewChars(EVICTION_PREVIEW_CHARS)
                        .build())
                .middleware(new TaskCircuitBreakerMiddleware(EventSourceEnum.MAIN))
                .middleware(new TaskBudgetGuardMiddleware(properties.getSandbox().getMaxIters()))
                .middleware(uploadStagingMiddleware);
        if (enableLongTermMemory) {
            harnessAgentExecutor.applyMemoryRoutes(builder, agentId());
        }
    }

    private Toolkit createToolkit() {
        Toolkit toolkit = new Toolkit();
        if (runCodeTool != null) {
            toolkit.registerAgentTool(runCodeTool);
        }
        if (batchWriteFilesTool != null) {
            toolkit.registerAgentTool(batchWriteFilesTool);
        }
        if (initWebAppTool != null) {
            toolkit.registerAgentTool(initWebAppTool);
        }
        if (stageWebPreviewTool != null) {
            toolkit.registerAgentTool(stageWebPreviewTool);
        }
        if (publishWorkspaceFilesTool != null) {
            toolkit.registerAgentTool(publishWorkspaceFilesTool);
        }
        if (webFetchAgentTool != null) {
            toolkit.registerAgentTool(webFetchAgentTool);
        }
        return toolkit;
    }
}
