package com.mcc.webagent.agent.telemetry;

import com.mcc.webagent.common.util.JsonUtils;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.DataBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ToolSchema;

import java.util.List;
import java.util.Map;

/**
 * 上下文 3 项构成启发式估算器（纯静态无状态工具）：
 * <ul>
 *   <li>严格对标 DSH 3 项分类：{@code systemTokens}（全部 {@link MsgRole#SYSTEM} 消息）、
 *       {@code toolsTokens}（{@link ToolSchema} 列表）、{@code messageTokens}（全部非 SYSTEM 消息）；</li>
 *   <li>完整覆盖 {@link TextBlock}、{@link ThinkingBlock}、{@link ToolUseBlock}、{@link ToolResultBlock}
 *       与 {@link ImageBlock}/{@link DataBlock}，确保 Task 模式下历史工具入参/输出比例准确；</li>
 *   <li>仅用于切分三色进度条内部占比，总上下文占用率始终锚定供应商实测 {@code inputTokens}。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-23
 */
public final class ContextBreakdownEstimator {

    private static final double CJK_TOKENS_PER_CHAR = 0.70d;
    private static final double OTHER_TOKENS_PER_CHAR = 0.25d;
    private static final int ROLE_OVERHEAD = 4;
    private static final int BLOCK_OVERHEAD = 4;
    private static final int TOOL_CALL_OVERHEAD = 8;
    private static final int TOOL_RESULT_OVERHEAD = 8;
    private static final int IMAGE_TOKEN_ESTIMATE = 512;

    private ContextBreakdownEstimator() {
    }

    /**
     * 估算单次发往模型的 {@code messages} 与 {@code tools} 的 3 项 Token 构成。
     */
    public static ContextBreakdown estimate(List<Msg> messages, List<ToolSchema> tools) {
        int systemTokens = 0;
        int messageTokens = 0;
        if (messages != null && !messages.isEmpty()) {
            for (Msg msg : messages) {
                if (msg == null) {
                    continue;
                }
                int tokens = estimateMessage(msg);
                if (msg.getRole() == MsgRole.SYSTEM) {
                    systemTokens += tokens;
                } else {
                    messageTokens += tokens;
                }
            }
        }
        int toolsTokens = estimateTools(tools);
        return new ContextBreakdown(systemTokens, toolsTokens, messageTokens);
    }

    static int estimateMessage(Msg msg) {
        if (msg == null) {
            return 0;
        }
        List<ContentBlock> blocks = msg.getContent();
        if (blocks == null || blocks.isEmpty()) {
            String text = msg.getTextContent();
            return (text == null || text.isEmpty()) ? 0 : estimateText(text) + ROLE_OVERHEAD;
        }
        int tokens = ROLE_OVERHEAD;
        if (msg.getName() != null && !msg.getName().isEmpty()) {
            tokens += estimateText(msg.getName());
        }
        for (ContentBlock block : blocks) {
            tokens += estimateBlock(block);
        }
        return tokens;
    }

    static int estimateBlock(ContentBlock block) {
        if (block == null) {
            return 0;
        }
        if (block instanceof TextBlock tb) {
            return estimateText(tb.getText()) + BLOCK_OVERHEAD;
        }
        if (block instanceof ThinkingBlock th) {
            return estimateText(th.getThinking()) + BLOCK_OVERHEAD;
        }
        if (block instanceof ToolUseBlock tu) {
            int tokens = TOOL_CALL_OVERHEAD;
            tokens += estimateText(tu.getName());
            tokens += estimateText(tu.getId());
            Map<String, Object> input = tu.getInput();
            if (input != null && !input.isEmpty()) {
                tokens += estimateText(JsonUtils.toJsonOrFallback(input, String.valueOf(input)));
            }
            if (tu.getContent() != null && !tu.getContent().isEmpty()) {
                tokens += estimateText(tu.getContent());
            }
            return tokens;
        }
        if (block instanceof ToolResultBlock tr) {
            int tokens = TOOL_RESULT_OVERHEAD;
            tokens += estimateText(tr.getName());
            tokens += estimateText(tr.getId());
            List<ContentBlock> output = tr.getOutput();
            if (output != null && !output.isEmpty()) {
                for (ContentBlock child : output) {
                    tokens += estimateBlock(child);
                }
            }
            return tokens;
        }
        if (block instanceof ImageBlock || block instanceof DataBlock) {
            return IMAGE_TOKEN_ESTIMATE + BLOCK_OVERHEAD;
        }
        return BLOCK_OVERHEAD + estimateText(block.toString());
    }

    static int estimateTools(List<ToolSchema> tools) {
        if (tools == null || tools.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (ToolSchema tool : tools) {
            if (tool == null) {
                continue;
            }
            total += BLOCK_OVERHEAD;
            total += estimateText(tool.getName());
            total += estimateText(tool.getDescription());
            Map<String, Object> params = tool.getParameters();
            if (params != null && !params.isEmpty()) {
                total += estimateText(JsonUtils.toJsonOrFallback(params, String.valueOf(params)));
            }
        }
        return total;
    }

    static int estimateText(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int cjkCount = 0;
        int otherCount = 0;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char ch = text.charAt(i);
            if (isCjkChar(ch)) {
                cjkCount++;
            } else {
                otherCount++;
            }
        }
        return (int) Math.ceil(cjkCount * CJK_TOKENS_PER_CHAR + otherCount * OTHER_TOKENS_PER_CHAR);
    }

    private static boolean isCjkChar(char ch) {
        return (ch >= '\u4E00' && ch <= '\u9FFF')
                || (ch >= '\u3400' && ch <= '\u4DBF')
                || (ch >= '\u3000' && ch <= '\u303F')
                || (ch >= '\uFF00' && ch <= '\uFFEF');
    }
}
