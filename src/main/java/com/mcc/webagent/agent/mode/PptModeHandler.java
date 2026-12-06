package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.context.TurnPptContext;
import com.mcc.webagent.agent.tool.PptAgentToolFactory;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.service.PptWorkflowService;
import com.mcc.webagent.service.VisualSelectionService;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.function.Consumer;

/**
 * PPT 演示文稿生成模式（{@code ppt}）策略处理器：
 * <ul>
 *   <li>主模型槽位：{@link ModelSlotEnum#PPT}（未配置时由执行器回退 {@code CHAT}）</li>
 *   <li>注册 4 个原生 {@link AgentTool} 受控领域工具</li>
 *   <li>每轮执行前自动拉取 {@link PptWorkflowService#buildAgentDeckSummary} 拼入 {@code <current_ppt_deck_state>}，
 *       并在用户点选具体幻灯片块时注入 {@code <selected_ppt_blocks>}，实现画布与对话精准协同</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
@RequiredArgsConstructor
public class PptModeHandler implements AgentModeHandler {

    private static final int PPT_MAX_ITERS = 10;

    private static final String IM_CHANNEL_HINT =
            "<im_channel_hint>当前用户在 IM 聊天框交互：默认视觉主题固定为 editorial（米白雅致），除非用户明确要求其他主题否则不要自行切换；生成大纲后请简要总结即可（系统会自动展示完整大纲明细），未收到用户明确确认前不要自动调用 generate_ppt_deck。</im_channel_hint>\n\n";

    private final HarnessAgentExecutor harnessExecutor;
    private final PptAgentToolFactory toolFactory;
    private final PptWorkflowService pptWorkflowService;
    private final VisualSelectionService visualSelectionService;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.PPT;
    }

    @Override
    public ModelSlotEnum primaryModelSlot() {
        return ModelSlotEnum.PPT;
    }

    /**
     * 每轮执行前注入最新 {@code ppt_deck} 轻量摘要与可选 {@code <selected_ppt_blocks>}（不落入用户可见消息气泡）。
     */
    public String buildEffectiveUserPrompt(TurnExecutionContext ctx) {
        StringBuilder sb = new StringBuilder();
        if (ctx.sourceChannel() != null && ctx.sourceChannel() != ChannelTypeEnum.WEB) {
            sb.append(IM_CHANNEL_HINT);
        }
        String deckSummary = pptWorkflowService.buildAgentDeckSummary(ctx.userId(), ctx.conversationId());
        if (deckSummary != null && !deckSummary.isBlank()) {
            sb.append("<current_ppt_deck_state>\n")
                    .append(deckSummary)
                    .append("\n</current_ppt_deck_state>\n\n");
        }
        if (visualSelectionService != null && ctx.selections() != null && !ctx.selections().isEmpty()) {
            String selectedBlocks = visualSelectionService.buildPptBlocksContext(
                    ctx.userId(), ctx.conversationId(), ctx.selections());
            if (selectedBlocks != null && !selectedBlocks.isBlank()) {
                sb.append(selectedBlocks).append("\n\n");
            }
        }
        if (ctx.attachmentIds() != null && !ctx.attachmentIds().isEmpty()) {
            sb.append("<attached_documents>已挂载 ")
                    .append(ctx.attachmentIds().size())
                    .append(" 份参考文档附件（调用 generate_ppt_outline 时会自动解析引用）</attached_documents>\n\n");
        }
        sb.append(ctx.buildPrefixedUserContent());
        return sb.toString();
    }

    @Override
    public void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady) {
        TurnPptContext pptContext = new TurnPptContext(
                ctx.userId(),
                ctx.conversationId(),
                ctx.turnId(),
                ctx.attachmentIds(),
                ctx.eventMapper(),
                ctx.stopRequested());
        String effectivePrompt = buildEffectiveUserPrompt(ctx);
        HarnessRunSpec spec = new HarnessRunSpec(
                mode(),
                HarnessRunSpec.DEFAULT_PROFILE,
                primaryModelSlot(),
                AgentPromptConstant.PPT_SYSTEM_PROMPT,
                PPT_MAX_ITERS,
                this::createToolkit,
                effectivePrompt,
                runtimeContext -> runtimeContext.put(TurnPptContext.class, pptContext),
                null);
        harnessExecutor.execute(ctx, spec, onHandleReady);
    }

    @Override
    public void evictStateCache(Long userId, String sessionId) {
        harnessExecutor.evictStateCache(mode(), userId, sessionId);
    }

    @Override
    public void evictStateCache(String agentUserKey, String sessionId) {
        harnessExecutor.evictStateCache(mode(), agentUserKey, sessionId);
    }

    private Toolkit createToolkit() {
        Toolkit toolkit = new Toolkit();
        for (AgentTool tool : toolFactory.createTools()) {
            toolkit.registerAgentTool(tool);
        }
        return toolkit;
    }
}
