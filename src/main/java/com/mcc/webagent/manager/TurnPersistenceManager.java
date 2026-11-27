package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.FinishReasonEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.MessageRoleEnum;
import com.mcc.webagent.common.enums.ToolCallStatusEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.mapper.ToolCallLogMapper;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.po.ToolCallLogPO;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 轮次持久化 Manager：集中封装 {@code chat_turn}、{@code chat_message}、
 * {@code chat_conversation} 与 {@code tool_call_log} 的组合数据库操作，
 * 并负责进程启动后的孤儿运行中轮次自愈清理。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
public class TurnPersistenceManager {

    private static final Logger logger = LoggerFactory.getLogger(TurnPersistenceManager.class);
    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=com.mcc.webagent.config.PgJsonbTypeHandler";
    private static final String RESTART_ERROR_CODE = "PROCESS_RESTART";

    private final ChatConversationMapper conversationMapper;
    private final ChatTurnMapper turnMapper;
    private final ChatMessageMapper messageMapper;
    private final ToolCallLogMapper toolCallLogMapper;

    @EventListener(ApplicationReadyEvent.class)
    public void reconcileOrphanTurns() {
        try {
            int updated = turnMapper.update(null, new LambdaUpdateWrapper<ChatTurnPO>()
                    .eq(ChatTurnPO::getStatus, TurnStatusEnum.RUNNING.getCode())
                    .set(ChatTurnPO::getStatus, TurnStatusEnum.ERROR.getCode())
                    .set(ChatTurnPO::getErrorCode, RESTART_ERROR_CODE)
                    .set(ChatTurnPO::getFinishedAt, OffsetDateTime.now()));
            if (updated > 0) {
                logger.warn("已将 {} 个因进程重启而中断的轮次收敛为 ERROR", updated);
            }
        } catch (Exception e) {
            logger.warn("启动自愈清理孤儿轮次失败：{}", e.getMessage());
        }
    }

    public ChatTurnPO insertRunningTurn(
            Long conversationId,
            Long userId,
            AgentModeEnum mode,
            String modelId,
            OffsetDateTime now) {

        ChatTurnPO turnPO = new ChatTurnPO();
        turnPO.setConversationId(conversationId);
        turnPO.setUserId(userId);
        turnPO.setMode(mode.getCode());
        turnPO.setStatus(TurnStatusEnum.RUNNING.getCode());
        turnPO.setLastSeq(0);
        turnPO.setModelId(modelId);
        turnPO.setPromptTokens(0);
        turnPO.setCompletionTokens(0);
        turnPO.setUsageDetail(Collections.emptyMap());
        turnPO.setToolCallCount(0);
        turnPO.setCreatedAt(now);

        try {
            turnMapper.insert(turnPO);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(ErrorCodeEnum.TURN_ACTIVE_CONFLICT);
        } catch (DataIntegrityViolationException e) {
            if (isActiveTurnConflict(e)) {
                throw BusinessException.of(ErrorCodeEnum.TURN_ACTIVE_CONFLICT);
            }
            throw e;
        }
        return turnPO;
    }

    public void saveUserMessageAndTouchConversation(
            ConversationDTO conv,
            Long turnId,
            String content,
            OffsetDateTime now) {

        Map<String, Object> userBlock = new LinkedHashMap<>(4);
        userBlock.put("type", MessageBlockTypeEnum.TEXT.getCode());
        userBlock.put("source", EventSourceEnum.MAIN.getCode());
        userBlock.put("text", content);

        ChatMessagePO userMessage = new ChatMessagePO();
        userMessage.setConversationId(conv.getId());
        userMessage.setTurnId(turnId);
        userMessage.setRole(MessageRoleEnum.USER.getCode());
        userMessage.setBlocks(List.of(userBlock));
        userMessage.setTextPreview(truncatePreview(content));
        userMessage.setCreatedAt(now);
        messageMapper.insert(userMessage);

        String updatedTitle = resolveUpdatedTitle(conv.getTitle(), content);
        int nextCount = (conv.getMessageCount() != null ? conv.getMessageCount() : 0) + 1;
        conversationMapper.update(
                null,
                new LambdaUpdateWrapper<ChatConversationPO>()
                        .eq(ChatConversationPO::getId, conv.getId())
                        .set(ChatConversationPO::getTitle, updatedTitle)
                        .set(ChatConversationPO::getLastMessageAt, now)
                        .set(ChatConversationPO::getMessageCount, nextCount)
                        .set(ChatConversationPO::getUpdatedAt, now));
        conv.setMessageCount(nextCount);
    }

    public Long saveAssistantMessageAndTouchConversation(
            Long conversationId,
            Long turnId,
            List<Map<String, Object>> blocks,
            String textPreview,
            FinishReasonEnum finishReason,
            OffsetDateTime finishedAt) {

        ChatMessagePO assistantMsg = new ChatMessagePO();
        assistantMsg.setConversationId(conversationId);
        assistantMsg.setTurnId(turnId);
        assistantMsg.setRole(MessageRoleEnum.ASSISTANT.getCode());
        assistantMsg.setBlocks(blocks != null ? blocks : Collections.emptyList());
        assistantMsg.setTextPreview(textPreview);
        assistantMsg.setFinishReason(finishReason.getCode());
        assistantMsg.setCreatedAt(finishedAt);
        messageMapper.insert(assistantMsg);

        ChatConversationPO latestConv = conversationMapper.selectOne(
                new LambdaQueryWrapper<ChatConversationPO>()
                        .select(ChatConversationPO::getId, ChatConversationPO::getMessageCount)
                        .eq(ChatConversationPO::getId, conversationId));
        int nextCount = (latestConv != null && latestConv.getMessageCount() != null
                ? latestConv.getMessageCount()
                : 0) + 1;
        conversationMapper.update(
                null,
                new LambdaUpdateWrapper<ChatConversationPO>()
                        .eq(ChatConversationPO::getId, conversationId)
                        .set(ChatConversationPO::getLastMessageAt, finishedAt)
                        .set(ChatConversationPO::getUpdatedAt, finishedAt)
                        .set(ChatConversationPO::getMessageCount, nextCount));

        return assistantMsg.getId();
    }

    public void finalizeTurnRecord(
            Long turnId,
            TurnStatusEnum finalStatus,
            int promptTokens,
            int completionTokens,
            Map<String, Object> usageDetail,
            int toolCallCount,
            long elapsedMs,
            String errorCode,
            OffsetDateTime finishedAt) {

        turnMapper.update(
                null,
                new LambdaUpdateWrapper<ChatTurnPO>()
                        .eq(ChatTurnPO::getId, turnId)
                        .set(ChatTurnPO::getStatus, finalStatus.getCode())
                        .set(ChatTurnPO::getPromptTokens, promptTokens)
                        .set(ChatTurnPO::getCompletionTokens, completionTokens)
                        .set(ChatTurnPO::getUsageDetail, usageDetail, JSONB_TYPE_HANDLER_MAPPING)
                        .set(ChatTurnPO::getToolCallCount, toolCallCount)
                        .set(ChatTurnPO::getElapsedMs, elapsedMs)
                        .set(ChatTurnPO::getErrorCode, errorCode)
                        .set(ChatTurnPO::getFinishedAt, finishedAt));
    }

    public void markActiveTurnStopped(Long turnId, OffsetDateTime now) {
        turnMapper.update(
                null,
                new LambdaUpdateWrapper<ChatTurnPO>()
                        .eq(ChatTurnPO::getId, turnId)
                        .in(ChatTurnPO::getStatus, TurnStatusEnum.activeStatusCodes())
                        .set(ChatTurnPO::getStatus, TurnStatusEnum.STOPPED.getCode())
                        .set(ChatTurnPO::getFinishedAt, now));
    }

    public void updateLastSeq(Long turnId, int lastSeq) {
        turnMapper.update(
                null,
                new LambdaUpdateWrapper<ChatTurnPO>()
                        .eq(ChatTurnPO::getId, turnId)
                        .set(ChatTurnPO::getLastSeq, lastSeq));
    }

    public ChatTurnPO requireOwnedTurn(Long userId, Long turnId) {
        if (turnId == null || turnId <= 0L) {
            throw BusinessException.badRequest("轮次 ID 非法");
        }
        ChatTurnPO turnPO = turnMapper.selectById(turnId);
        if (turnPO == null) {
            throw BusinessException.notFound("轮次不存在：" + turnId);
        }
        if (!Objects.equals(userId, turnPO.getUserId())) {
            throw BusinessException.forbidden("无权访问轮次：" + turnId);
        }
        return turnPO;
    }

    public boolean shouldInjectSeedContext(ConversationDTO conv, Long currentTurnId) {
        if (conv.getSeedContext() == null || conv.getSeedContext().isBlank()) {
            return false;
        }
        Long priorTurns = turnMapper.selectCount(
                new LambdaQueryWrapper<ChatTurnPO>()
                        .eq(ChatTurnPO::getConversationId, conv.getId())
                        .lt(ChatTurnPO::getId, currentTurnId));
        return priorTurns == null || priorTurns == 0L;
    }

    public void saveToolCallLog(
            ChatTurnPO turn,
            String source,
            String callId,
            String toolName,
            Map<String, Object> args,
            ToolCallStatusEnum status,
            int outputChars,
            boolean offloaded,
            Integer exitCode,
            long costMs,
            String errorMsg) {
        try {
            ToolCallLogPO entry = new ToolCallLogPO();
            entry.setTurnId(turn.getId());
            entry.setConversationId(turn.getConversationId());
            entry.setUserId(turn.getUserId());
            entry.setSource(source);
            entry.setCallId(callId);
            entry.setToolName(toolName);
            entry.setArgs(args);
            entry.setStatus(status.getAuditCode());
            entry.setOutputChars(outputChars);
            entry.setOffloaded(offloaded);
            entry.setExitCode(exitCode);
            entry.setCostMs(costMs);
            entry.setErrorMsg(errorMsg);
            entry.setCreatedAt(OffsetDateTime.now());
            toolCallLogMapper.insert(entry);
        } catch (Exception e) {
            logger.warn("写入 tool_call_log 失败，turnId={}, tool={}, error={}", turn.getId(), toolName, e.getMessage());
        }
    }

    private static String truncatePreview(String content) {
        if (content == null) {
            return "";
        }
        return content.length() > ChatConstant.MAX_TEXT_PREVIEW_LENGTH
                ? content.substring(0, ChatConstant.MAX_TEXT_PREVIEW_LENGTH)
                : content;
    }

    private static String resolveUpdatedTitle(String currentTitle, String content) {
        if (currentTitle != null && !currentTitle.isBlank()
                && !ChatConstant.DEFAULT_CONVERSATION_TITLE.equals(currentTitle)) {
            return currentTitle;
        }
        String snippet = content.trim().replaceAll("\\s+", " ");
        return snippet.length() > ChatConstant.AUTO_TITLE_SNIPPET_LENGTH
                ? snippet.substring(0, ChatConstant.AUTO_TITLE_SNIPPET_LENGTH)
                : snippet;
    }

    private static boolean isActiveTurnConflict(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            String msg = cur.getMessage();
            if (msg != null && (msg.contains("uk_turn_active") || msg.contains("23505") || msg.contains("duplicate key"))) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }
}
