package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.middleware.TaskCircuitBreakerMiddleware;
import com.mcc.webagent.agent.sandbox.SandboxSlotQuota;
import com.mcc.webagent.agent.tool.TaskAgentTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.service.VisualSelectionService;
import com.mcc.webagent.strategy.sandbox.SandboxProviderExecutor;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 通用 Task 工作模式（{@code task}）沙箱编排处理器：
 * <ul>
 *   <li>沙箱生命周期、工作区快照恢复、Skill 静态投影与基础文件工具全部交由 AgentScope 原生托管；</li>
 *   <li>通过 {@link SandboxProviderExecutor} 按配置无缝切换本地 Docker 与阿里云 AgentRun 等引擎；</li>
 *   <li>所有 {@link TaskAgentTool} 作为无状态 Spring Bean 自动收集注册；用户上传附件在沙箱就绪后内存直传至 {@code /workspace/uploads/}。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Component
@RequiredArgsConstructor
public class TaskModeHandler implements AgentModeHandler {

    private static final int EVICTION_MAX_RESULT_CHARS = 12_000;
    private static final int EVICTION_PREVIEW_CHARS = 4_000;

    private final WebAgentProperties properties;
    private final HarnessAgentExecutor harnessAgentExecutor;
    private final AgentSkillRepository skillRepository;
    private final SandboxProviderExecutor sandboxProviderExecutor;
    private final SandboxSlotQuota sandboxSlotQuota;
    private final List<TaskAgentTool> taskTools;
    private final VisualSelectionService visualSelectionService;
    private final ArtifactManager artifactManager;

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

        String activeProvider = sandboxProviderExecutor.resolveStrategy().provider();
        try (SandboxSlotQuota.SlotHandle ignored = sandboxSlotQuota.acquire(
                activeProvider, sandboxProviderExecutor.resolveMaxConcurrent())) {
            List<ArtifactManager.StagedUploadFile> uploads = artifactManager.listStagedUploadFiles(
                    ctx.userId(), ctx.conversationId(), ctx.attachmentIds());
            AtomicReference<AbstractSandboxFilesystem> sandboxFsRef = new AtomicReference<>();
            HarnessRunSpec runSpec = HarnessRunSpec.builder()
                    .mode(mode())
                    .primaryModelSlot(primaryModelSlot())
                    .systemPrompt(AgentPromptConstant.TASK_SYSTEM_PROMPT)
                    .maxIters(properties.getSandbox().getMaxIters())
                    .effectiveUserInput(effectiveInput)
                    .contextCustomizer(rc -> rc.put(AbstractSandboxFilesystem.class, sandboxFsRef.get()))
                    .build();

            Toolkit toolkit = new Toolkit();
            if (taskTools != null) {
                taskTools.forEach(toolkit::registerAgentTool);
            }

            HarnessAgent.Builder builder = harnessAgentExecutor
                    .createBaseBuilder(runSpec, harnessAgentExecutor.resolveWorkspaceDir(agentId()))
                    .filesystem(sandboxProviderExecutor.resolveSpec())
                    .skillRepository(skillRepository)
                    .toolkit(toolkit)
                    .toolResultEviction(ToolResultEvictionConfig.builder()
                            .maxResultChars(EVICTION_MAX_RESULT_CHARS)
                            .previewChars(EVICTION_PREVIEW_CHARS)
                            .build())
                    .middleware(new TaskCircuitBreakerMiddleware(EventSourceEnum.MAIN));
            if (!uploads.isEmpty()) {
                builder.middleware(createUploadStagingMiddleware(uploads));
            }
            harnessAgentExecutor.applyMemoryRoutes(builder, agentId());

            try (HarnessAgent agent = builder.build()) {
                sandboxFsRef.set((AbstractSandboxFilesystem) agent.getWorkspaceManager().getFilesystem());
                harnessAgentExecutor.executeWithAgent(agent, ctx, runSpec, onHandleReady);
            }
        }
    }

    private static MiddlewareBase createUploadStagingMiddleware(List<ArtifactManager.StagedUploadFile> uploads) {
        List<Map.Entry<String, byte[]>> entries = uploads.stream()
                .map(u -> Map.entry("uploads/" + u.safeFilename(), u.bytes()))
                .toList();
        return new MiddlewareBase() {
            @Override
            public Flux<AgentEvent> onAgent(
                    Agent agent, RuntimeContext rc, AgentInput input, Function<AgentInput, Flux<AgentEvent>> next) {
                AbstractSandboxFilesystem fs = rc != null ? rc.get(AbstractSandboxFilesystem.class) : null;
                if (fs != null) {
                    fs.uploadFiles(rc, entries);
                }
                return next.apply(input);
            }
        };
    }
}
