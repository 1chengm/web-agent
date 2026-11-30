package com.mcc.webagent.manager;

import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.MessageRoleEnum;
import com.mcc.webagent.model.po.ChatMessagePO;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.DistributedStore;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * AgentScope 2.0.5 状态存储管理器：统一封装第三方 {@link AgentStateStore} 的水位读取、
 * 会话分支/升级派生的无损状态克隆，以及编辑最后一轮提问前的状态精确回滚（供 {@code ConversationService} 与 {@code TurnService} 共享）。
 * <p>
 * 领域规则保证仅允许同模式分支（{@code Fork}）以及 {@code chat -> web_app / ppt} 单向升级派生（{@code Promote}），
 * 且 {@code Tools(chat) ⊆ Tools(target)}，因此状态克隆无需剥离任何工具块即可实现零信息损失。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
@RequiredArgsConstructor
public class AgentStateManager {

    private static final Logger logger = LoggerFactory.getLogger(AgentStateManager.class);
    static final String AGENT_STATE_KEY = "agent_state";

    private final ObjectProvider<DistributedStore> distributedStoreProvider;

    /**
     * 读取指定用户会话当前 {@link AgentState#getContext()} 消息条数水位。
     *
     * @param userId    用户 ID
     * @param sessionId AgentScope 会话标识
     * @return 上下文消息数量，存储不可用或状态缺失时返回 {@code 0}
     */
    public int getContextSize(Long userId, String sessionId) {
        if (userId == null || sessionId == null || sessionId.isBlank()) {
            return 0;
        }
        AgentStateStore stateStore = resolveStateStore();
        if (stateStore == null) {
            return 0;
        }
        try {
            return stateStore.get(String.valueOf(userId), sessionId, AGENT_STATE_KEY, AgentState.class)
                    .map(AgentState::getContext)
                    .map(List::size)
                    .orElse(0);
        } catch (Exception e) {
            logger.warn("读取 AgentState 上下文水位失败，userId={}, sessionId={}, error={}",
                    userId, sessionId, e.getMessage());
            return 0;
        }
    }

    /**
     * 为同模式分支（Fork）或有条件升级派生（Promote）无损克隆源会话的 {@link AgentState} 至目标会话：
     * <ul>
     *   <li>若存在精确水位 {@code sliceLimit} 或为全量克隆，则直接切片/克隆原始 {@link AgentState#getContext()}；</li>
     *   <li>若为二次分支的中途截断（{@code truncated == true && sliceLimit == null}）或源状态缺失，则安全基于
     *       {@code clonedMessages} 重建上下文，避免泄露锚点之后的对话；</li>
     *   <li>发生中途截断时自动清空过期 {@code summary}，防止锚点之后的压缩摘要污染新分支。</li>
     * </ul>
     *
     * @param userId          所属用户 ID
     * @param sourceSessionId 源会话 AgentScope sessionId
     * @param targetSessionId 目标会话 AgentScope sessionId
     * @param sliceLimit      可选上下文切片上限（非负且小于源长度时截断）
     * @param truncated       是否属于中途截断派生（锚点后仍有未克隆的源消息）
     * @param clonedMessages  已克隆的业务消息列表（用于缺水位截断或源状态缺失时安全重建）
     */
    public void cloneState(
            Long userId,
            String sourceSessionId,
            String targetSessionId,
            Integer sliceLimit,
            boolean truncated,
            List<ChatMessagePO> clonedMessages) {
        if (userId == null || targetSessionId == null || targetSessionId.isBlank()) {
            return;
        }
        AgentStateStore stateStore = resolveStateStore();
        if (stateStore == null) {
            return;
        }
        String uid = String.valueOf(userId);
        Optional<AgentState> sourceOpt = (sourceSessionId != null && !sourceSessionId.isBlank())
                ? stateStore.get(uid, sourceSessionId, AGENT_STATE_KEY, AgentState.class)
                : Optional.empty();

        boolean canSliceRawState = sourceOpt.isPresent()
                && sourceOpt.get().getContext() != null
                && !sourceOpt.get().getContext().isEmpty()
                && !(truncated && sliceLimit == null);

        if (canSliceRawState) {
            AgentState sourceState = sourceOpt.get();
            List<Msg> sourceContext = sourceState.getContext();
            int limit = (sliceLimit != null && sliceLimit >= 0 && sliceLimit < sourceContext.size())
                    ? sliceLimit
                    : sourceContext.size();
            boolean isSliced = truncated || limit < sourceContext.size();
            String summary = isSliced ? null : sourceState.getSummary();
            saveState(stateStore, uid, targetSessionId, summary, new ArrayList<>(sourceContext.subList(0, limit)));
            return;
        }

        if (clonedMessages != null && !clonedMessages.isEmpty()) {
            List<Msg> rebuilt = rebuildMessagesFromHistory(clonedMessages);
            if (!rebuilt.isEmpty()) {
                String summary = truncated ? null : sourceOpt.map(AgentState::getSummary).orElse(null);
                saveState(stateStore, uid, targetSessionId, summary, rebuilt);
            }
        }
    }

    /**
     * 在编辑最后一条用户提问并重答前，将 {@link AgentState} 精确回滚至上一轮执行前的水位。
     * <p>优先使用 {@code beforeContextSize} 截断；缺失水位时依次降级为反向截断最后一条 USER 消息，
     * 或基于剩余业务历史消息列表重建。</p>
     *
     * @param userId            所属用户 ID
     * @param sessionId         会话 AgentScope sessionId
     * @param beforeContextSize 最后一轮执行前记录的上下文水位（可为空）
     * @param remainingMessages 回滚后应保留的历史业务消息列表（按时间正序）
     */
    public void rewindStateBeforeLastTurn(
            Long userId,
            String sessionId,
            Integer beforeContextSize,
            List<ChatMessagePO> remainingMessages) {
        if (userId == null || sessionId == null || sessionId.isBlank()) {
            return;
        }
        AgentStateStore stateStore = resolveStateStore();
        if (stateStore == null) {
            return;
        }
        String uid = String.valueOf(userId);
        Optional<AgentState> currentOpt = stateStore.get(uid, sessionId, AGENT_STATE_KEY, AgentState.class);

        if (beforeContextSize != null && beforeContextSize >= 0 && currentOpt.isPresent()) {
            AgentState current = currentOpt.get();
            List<Msg> context = current.getContext() != null ? current.getContext() : Collections.emptyList();
            if (context.size() >= beforeContextSize) {
                List<Msg> truncated = new ArrayList<>(context.subList(0, beforeContextSize));
                saveState(stateStore, uid, sessionId, current.getSummary(), truncated);
                return;
            }
        }

        if (currentOpt.isPresent()
                && currentOpt.get().getContext() != null
                && !currentOpt.get().getContext().isEmpty()) {
            AgentState current = currentOpt.get();
            List<Msg> context = current.getContext();
            int lastUserIdx = findLastUserPromptIndex(context);
            if (lastUserIdx >= 0) {
                List<Msg> truncated = new ArrayList<>(context.subList(0, lastUserIdx));
                saveState(stateStore, uid, sessionId, current.getSummary(), truncated);
                return;
            }
        }

        List<Msg> rebuilt = rebuildMessagesFromHistory(remainingMessages);
        String summary = currentOpt.map(AgentState::getSummary).orElse(null);
        saveState(stateStore, uid, sessionId, summary, rebuilt);
    }

    private AgentStateStore resolveStateStore() {
        DistributedStore store = distributedStoreProvider != null
                ? distributedStoreProvider.getIfAvailable()
                : null;
        return store != null ? store.agentStateStore() : null;
    }

    private static void saveState(
            AgentStateStore stateStore,
            String uid,
            String sessionId,
            String summary,
            List<Msg> context) {
        AgentState updated = AgentState.builder()
                .userId(uid)
                .sessionId(sessionId)
                .summary(summary)
                .context(context != null ? context : Collections.emptyList())
                .build();
        stateStore.save(uid, sessionId, AGENT_STATE_KEY, updated);
    }

    private static int findLastUserPromptIndex(List<Msg> context) {
        for (int i = context.size() - 1; i >= 0; i--) {
            Msg msg = context.get(i);
            if (msg == null || msg.getRole() != MsgRole.USER) {
                continue;
            }
            boolean onlyToolResult = msg.hasContentBlocks(ToolResultBlock.class)
                    && !msg.hasContentBlocks(TextBlock.class);
            if (!onlyToolResult) {
                return i;
            }
        }
        return -1;
    }

    private static List<Msg> rebuildMessagesFromHistory(List<ChatMessagePO> history) {
        if (history == null || history.isEmpty()) {
            return Collections.emptyList();
        }
        List<Msg> rebuilt = new ArrayList<>(history.size());
        for (ChatMessagePO item : history) {
            if (item == null) {
                continue;
            }
            MsgRole role;
            if (MessageRoleEnum.USER.getCode().equalsIgnoreCase(item.getRole())) {
                role = MsgRole.USER;
            } else if (MessageRoleEnum.ASSISTANT.getCode().equalsIgnoreCase(item.getRole())) {
                role = MsgRole.ASSISTANT;
            } else {
                continue;
            }
            String text = extractTextFromMessagePO(item);
            if (text.isBlank()) {
                continue;
            }
            rebuilt.add(Msg.builder().role(role).textContent(text).build());
        }
        return rebuilt;
    }

    private static String extractTextFromMessagePO(ChatMessagePO message) {
        if (message.getBlocks() != null && !message.getBlocks().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> block : message.getBlocks()) {
                if (block != null
                        && MessageBlockTypeEnum.TEXT.matches(block.get("type"))
                        && block.get("text") != null) {
                    String piece = String.valueOf(block.get("text")).trim();
                    if (!piece.isEmpty()) {
                        if (!sb.isEmpty()) {
                            sb.append('\n');
                        }
                        sb.append(piece);
                    }
                }
            }
            if (!sb.isEmpty()) {
                return sb.toString().trim();
            }
        }
        return message.getTextPreview() != null ? message.getTextPreview().trim() : "";
    }
}
