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
 * 支持按双键模型传入字符串隔离键 {@code agentUserKey}（DM/Web 为 {@code String.valueOf(userId)}，群聊为 {@code group:{channel}:{groupId}}）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
@RequiredArgsConstructor
public class AgentStateManager {

    private static final Logger logger = LoggerFactory.getLogger(AgentStateManager.class);
    static final String AGENT_STATE_KEY = "agent_state";
    private static final String SUMMARY_NOTE_USER_PREFIX = "[系统任务记录] ";
    private static final String SUMMARY_NOTE_ASSISTANT_ACK = "已同步记录上述任务进展，后续对话我将直接衔接该背景信息。";

    private final ObjectProvider<DistributedStore> distributedStoreProvider;

    /**
     * 读取指定用户会话当前 {@link AgentState#getContext()} 消息条数水位。
     */
    public int getContextSize(Long userId, String sessionId) {
        if (userId == null) {
            return 0;
        }
        return getContextSize(String.valueOf(userId), sessionId);
    }

    /**
     * 按隔离键 {@code agentUserKey} 读取会话当前 {@link AgentState#getContext()} 消息条数水位。
     */
    public int getContextSize(String agentUserKey, String sessionId) {
        if (agentUserKey == null || agentUserKey.isBlank() || sessionId == null || sessionId.isBlank()) {
            return 0;
        }
        AgentStateStore stateStore = resolveStateStore();
        if (stateStore == null) {
            return 0;
        }
        try {
            return stateStore.get(agentUserKey, sessionId, AGENT_STATE_KEY, AgentState.class)
                    .map(AgentState::getContext)
                    .map(List::size)
                    .orElse(0);
        } catch (Exception e) {
            logger.warn("读取 AgentState 上下文水位失败，agentUserKey={}, sessionId={}, error={}",
                    agentUserKey, sessionId, e.getMessage());
            return 0;
        }
    }

    /**
     * 为同模式分支（Fork）或有条件升级派生（Promote）无损克隆源会话的 {@link AgentState} 至目标会话。
     */
    public void cloneState(
            Long userId,
            String sourceSessionId,
            String targetSessionId,
            Integer sliceLimit,
            boolean truncated,
            List<ChatMessagePO> clonedMessages) {
        if (userId == null) {
            return;
        }
        cloneState(String.valueOf(userId), sourceSessionId, targetSessionId, sliceLimit, truncated, clonedMessages);
    }

    /**
     * 按隔离键 {@code agentUserKey} 无损克隆源会话的 {@link AgentState} 至目标会话。
     */
    public void cloneState(
            String agentUserKey,
            String sourceSessionId,
            String targetSessionId,
            Integer sliceLimit,
            boolean truncated,
            List<ChatMessagePO> clonedMessages) {
        if (agentUserKey == null || agentUserKey.isBlank() || targetSessionId == null || targetSessionId.isBlank()) {
            return;
        }
        AgentStateStore stateStore = resolveStateStore();
        if (stateStore == null) {
            return;
        }
        Optional<AgentState> sourceOpt = (sourceSessionId != null && !sourceSessionId.isBlank())
                ? stateStore.get(agentUserKey, sourceSessionId, AGENT_STATE_KEY, AgentState.class)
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
            saveState(stateStore, agentUserKey, targetSessionId, summary, new ArrayList<>(sourceContext.subList(0, limit)));
            return;
        }

        if (clonedMessages != null && !clonedMessages.isEmpty()) {
            List<Msg> rebuilt = rebuildMessagesFromHistory(clonedMessages);
            if (!rebuilt.isEmpty()) {
                String summary = truncated ? null : sourceOpt.map(AgentState::getSummary).orElse(null);
                saveState(stateStore, agentUserKey, targetSessionId, summary, rebuilt);
            }
        }
    }

    /**
     * 在编辑最后一条用户提问并重答前，将 {@link AgentState} 精确回滚至上一轮执行前的水位。
     */
    public void rewindStateBeforeLastTurn(
            Long userId,
            String sessionId,
            Integer beforeContextSize,
            List<ChatMessagePO> remainingMessages) {
        if (userId == null) {
            return;
        }
        rewindStateBeforeLastTurn(String.valueOf(userId), sessionId, beforeContextSize, remainingMessages);
    }

    /**
     * 按隔离键 {@code agentUserKey} 在编辑最后一条用户提问并重答前精确回滚 {@link AgentState}。
     */
    public void rewindStateBeforeLastTurn(
            String agentUserKey,
            String sessionId,
            Integer beforeContextSize,
            List<ChatMessagePO> remainingMessages) {
        if (agentUserKey == null || agentUserKey.isBlank() || sessionId == null || sessionId.isBlank()) {
            return;
        }
        AgentStateStore stateStore = resolveStateStore();
        if (stateStore == null) {
            return;
        }
        Optional<AgentState> currentOpt = stateStore.get(agentUserKey, sessionId, AGENT_STATE_KEY, AgentState.class);

        if (beforeContextSize != null && beforeContextSize >= 0 && currentOpt.isPresent()) {
            AgentState current = currentOpt.get();
            List<Msg> context = current.getContext() != null ? current.getContext() : Collections.emptyList();
            if (context.size() >= beforeContextSize) {
                List<Msg> truncated = new ArrayList<>(context.subList(0, beforeContextSize));
                saveState(stateStore, agentUserKey, sessionId, current.getSummary(), truncated);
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
                saveState(stateStore, agentUserKey, sessionId, current.getSummary(), truncated);
                return;
            }
        }

        List<Msg> rebuilt = rebuildMessagesFromHistory(remainingMessages);
        String summary = currentOpt.map(AgentState::getSummary).orElse(null);
        saveState(stateStore, agentUserKey, sessionId, summary, rebuilt);
    }

    /**
     * 向主干会话 {@link AgentState#getContext()} 追加一条分支任务里程碑记录：
     * 严格以 {@code USER + ASSISTANT} 成对交替写入，兼容空上下文与末尾为 {@code ASSISTANT} 的场景，
     * 彻底规避大模型 API 角色交替校验 400 报错；保留原有 {@code summary} 不被覆盖。
     * <p>调用方须紧接着驱逐对应 {@code HarnessAgent} 的 JVM 内存状态缓存以立即生效。</p>
     *
     * @param agentUserKey AgentScope 隔离键（DM 为 userId 字符串，群聊为 {@code group:{channel}:{groupId}}）
     * @param sessionId    主干会话 AgentScope sessionId
     * @param summaryNote  精简里程碑摘要内容
     */
    public void appendSummaryNote(String agentUserKey, String sessionId, String summaryNote) {
        if (agentUserKey == null || agentUserKey.isBlank()
                || sessionId == null || sessionId.isBlank()
                || summaryNote == null || summaryNote.isBlank()) {
            return;
        }
        AgentStateStore stateStore = resolveStateStore();
        if (stateStore == null) {
            return;
        }
        Optional<AgentState> currentOpt = stateStore.get(agentUserKey, sessionId, AGENT_STATE_KEY, AgentState.class);
        List<Msg> context = currentOpt
                .map(AgentState::getContext)
                .map(ArrayList::new)
                .orElseGet(ArrayList::new);
        String summary = currentOpt.map(AgentState::getSummary).orElse(null);

        context.add(Msg.builder()
                .role(MsgRole.USER)
                .textContent(SUMMARY_NOTE_USER_PREFIX + summaryNote.trim())
                .build());
        context.add(Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent(SUMMARY_NOTE_ASSISTANT_ACK)
                .build());
        saveState(stateStore, agentUserKey, sessionId, summary, context);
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
