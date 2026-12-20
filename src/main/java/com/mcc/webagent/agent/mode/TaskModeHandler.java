package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.middleware.TaskCircuitBreakerMiddleware;
import com.mcc.webagent.agent.sandbox.LazyTaskSandboxSession;
import com.mcc.webagent.agent.sandbox.SandboxSpecFactory;
import com.mcc.webagent.agent.sandbox.UserSandboxLock;
import com.mcc.webagent.agent.tool.TaskAgentToolFactory;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.service.VisualSelectionService;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Consumer;

/**
 * 通用 Task 工作模式（{@code task}）单层沙箱编排处理器：
 * <ul>
 *   <li>单轮内 Lazy 懒启动容器（{@link LazyTaskSandboxSession} 自管理宿主机临时目录生命周期），纯讨论轮 0 容器开销；</li>
 *   <li>委托 {@link HarnessAgentExecutor} 装配基础 Builder、记忆路由与流式执行，委托 {@link TaskAgentToolFactory} 装配领域工具；</li>
 *   <li>按需渐进披露 Vue 可视化点选规范，纯脚本/数据分析/Skill 轮次零前端提示词噪音。</li>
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
    private final SandboxSpecFactory sandboxSpecFactory;
    private final UserSandboxLock userSandboxLock;
    private final TaskAgentToolFactory taskAgentToolFactory;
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

        AgentMemoryPolicy memoryPolicy = AgentMemoryPolicy.fromContext(ctx);
        try (LazyTaskSandboxSession sandboxSession = new LazyTaskSandboxSession(
                ctx, properties, sandboxSpecFactory, userSandboxLock,
                harnessAgentExecutor.distributedStore(), artifactManager)) {

            AbstractFilesystem effectiveFs = harnessAgentExecutor.wrapSandboxWithMemoryRoutes(
                    sandboxSession.filesystem(), agentId(), memoryPolicy);
            HarnessRunSpec runSpec = HarnessRunSpec.builder()
                    .mode(mode())
                    .primaryModelSlot(primaryModelSlot())
                    .systemPrompt(AgentPromptConstant.TASK_SYSTEM_PROMPT)
                    .maxIters(properties.getSandbox().getMaxIters())
                    .effectiveUserInput(effectiveInput)
                    .extraInterruptHook(sandboxSession::markSkipSnapshot)
                    .build();

            try (HarnessAgent agent = harnessAgentExecutor.createBaseBuilder(
                            runSpec, sandboxSession.hostWorkspaceScratch(), memoryPolicy)
                    .abstractFilesystem(effectiveFs)
                    .skillRepository(skillRepository)
                    .toolkit(taskAgentToolFactory.createToolkit(sandboxSession))
                    .toolResultEviction(ToolResultEvictionConfig.builder()
                            .maxResultChars(EVICTION_MAX_RESULT_CHARS)
                            .previewChars(EVICTION_PREVIEW_CHARS)
                            .build())
                    .middleware(new TaskCircuitBreakerMiddleware(EventSourceEnum.MAIN))
                    .build()) {
                harnessAgentExecutor.executeWithAgent(agent, ctx, runSpec, onHandleReady);
            } catch (Throwable t) {
                sandboxSession.markSkipSnapshotIfInterrupted(t);
                throw t;
            }
        }
    }
}
