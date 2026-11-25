package com.mcc.webagent.chat.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.chat.entity.ChatConversationDO;
import com.mcc.webagent.chat.entity.ChatMessageDO;
import com.mcc.webagent.chat.entity.ChatTurnDO;
import com.mcc.webagent.chat.entity.ToolCallLogDO;
import com.mcc.webagent.chat.mapper.ChatConversationMapper;
import com.mcc.webagent.chat.mapper.ChatMessageMapper;
import com.mcc.webagent.chat.mapper.ChatTurnMapper;
import com.mcc.webagent.chat.mapper.ToolCallLogMapper;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.constant.ChatConsts;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.FinishReasonEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.MessageRoleEnum;
import com.mcc.webagent.common.enums.ToolCallStatusEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
 * {@code chat_conversation} 与 {@code tool_call_log} 的组合数据库操作，保持 Service 层职责单一。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
public class TurnPersistenceManager {

    private static final Logger logger = LoggerFactory.getLogger(TurnPersistenceManager.class);
    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=com.mcc.webagent.common.PgJsonbTypeHandler";

    private final ChatConversationMapper conversationMapper;
    private final ChatTurnMapper turnMapper;
    private final ChatMessageMapper messageMapper;
    private final ToolCallLogMapper toolCallLogMapper;

    @Autowired
    public TurnPersistenceManager(
            ObjectProvider<ChatConversationMapper> conversationMapperProvider,
            ObjectProvider<ChatTurnMapper> turnMapperProvider,
            ObjectProvider<ChatMessageMapper> messageMapperProvider,
            ObjectProvider<ToolCallLogMapper> toolCallLogMapperProvider) {
        this(
                conversationMapperProvider.getIfAvailable(),
                turnMapperProvider.getIfAvailable(),
                messageMapperProvider.getIfAvailable(),
                toolCallLogMapperProvider.getIfAvailable());
    }

    public TurnPersistenceManager(
            ChatConversationMapper conversationMapper,
            ChatTurnMapper turnMapper,
            ChatMessageMapper messageMapper,
            ToolCallLogMapper toolCallLogMapper) {
        this.conversationMapper = conversationMapper;
        this.turnMapper = turnMapper;
        this.messageMapper = messageMapper;
        this.toolCallLogMapper = toolCallLogMapper;
    }

    /**
     * 插入一条运行中的 {@code chat_turn} 记录，依赖唯一部分索引 {@code uk_turn_active} 拦截同会话并发冲突。
     *
     * @param conversationId 会话 ID
     * @param userId         用户 ID
     * @param mode           交互模式枚举
     * @param modelId        主推理模型 ID
     * @param now            当前时间
     * @return 已持久化的轮次实体
     */
    public ChatTurnDO insertRunningTurn(
            Long conversationId,
            Long userId,
            AgentModeEnum mode,
            String modelId,
            OffsetDateTime now) {

        ChatTurnDO turnDO = new ChatTurnDO();
        turnDO.setConversationId(conversationId);
        turnDO.setUserId(userId);
        turnDO.setMode(mode.getCode());
        turnDO.setStatus(TurnStatusEnum.RUNNING.getCode());
        turnDO.setLastSeq(0);
        turnDO.setModelId(modelId);
        turnDO.setPromptTokens(0);
        turnDO.setCompletionTokens(0);
        turnDO.setUsageDetail(Collections.emptyMap());
        turnDO.setToolCallCount(0);
        turnDO.setCreatedAt(now);

        try {
            requireTurnMapper().insert(turnDO);
        } catch (DuplicateKeyException e) {
            throw ApiException.of(ErrorCodeEnum.TURN_ACTIVE_CONFLICT);
        } catch (DataIntegrityViolationException e) {
            if (isActiveTurnConflict(e)) {
                throw ApiException.of(ErrorCodeEnum.TURN_ACTIVE_CONFLICT);
            }
            throw e;
        }
        return turnDO;
    }

    /**
     * 持久化用户提问消息并刷新会话标题与活跃时间。
     *
     * @param conv    会话实体
     * @param turnId  轮次 ID
     * @param content 用户文本内容
     * @param now     当前时间
     */
    public void saveUserMessageAndTouchConversation(
            ChatConversationDO conv,
            Long turnId,
            String content,
            OffsetDateTime now) {

        Map<String, Object> userBlock = new LinkedHashMap<>(4);
        userBlock.put("type", MessageBlockTypeEnum.TEXT.getCode());
        userBlock.put("source", EventSourceEnum.MAIN.getCode());
        userBlock.put("text", content);

        ChatMessageDO userMessage = new ChatMessageDO();
        userMessage.setConversationId(conv.getId());
        userMessage.setTurnId(turnId);
        userMessage.setRole(MessageRoleEnum.USER.getCode());
        userMessage.setBlocks(List.of(userBlock));
        userMessage.setTextPreview(truncatePreview(content));
        userMessage.setCreatedAt(now);
        requireMessageMapper().insert(userMessage);

        String updatedTitle = resolveUpdatedTitle(conv.getTitle(), content);
        int nextCount = (conv.getMessageCount() != null ? conv.getMessageCount() : 0) + 1;
        requireConversationMapper().update(
                null,
                new LambdaUpdateWrapper<ChatConversationDO>()
                        .eq(ChatConversationDO::getId, conv.getId())
                        .set(ChatConversationDO::getTitle, updatedTitle)
                        .set(ChatConversationDO::getLastMessageAt, now)
                        .set(ChatConversationDO::getMessageCount, nextCount)
                        .set(ChatConversationDO::getUpdatedAt, now));
        conv.setMessageCount(nextCount);
    }

    /**
     * 持久化助手回复消息并递增会话消息计数。
     *
     * @param conversationId 会话 ID
     * @param turnId         轮次 ID
     * @param blocks         结构化 UI 块列表
     * @param textPreview    纯文本摘要
     * @param finishReason   结束原因枚举
     * @param finishedAt     完成时间
     * @return 新插入的消息 ID
     */
    public Long saveAssistantMessageAndTouchConversation(
            Long conversationId,
            Long turnId,
            List<Map<String, Object>> blocks,
            String textPreview,
            FinishReasonEnum finishReason,
            OffsetDateTime finishedAt) {

        ChatMessageDO assistantMsg = new ChatMessageDO();
        assistantMsg.setConversationId(conversationId);
        assistantMsg.setTurnId(turnId);
        assistantMsg.setRole(MessageRoleEnum.ASSISTANT.getCode());
        assistantMsg.setBlocks(blocks != null ? blocks : Collections.emptyList());
        assistantMsg.setTextPreview(textPreview);
        assistantMsg.setFinishReason(finishReason.getCode());
        assistantMsg.setCreatedAt(finishedAt);
        requireMessageMapper().insert(assistantMsg);

        ChatConversationDO latestConv = requireConversationMapper().selectOne(
                new LambdaQueryWrapper<ChatConversationDO>()
                        .select(ChatConversationDO::getId, ChatConversationDO::getMessageCount)
                        .eq(ChatConversationDO::getId, conversationId));
        int nextCount = (latestConv != null && latestConv.getMessageCount() != null
                ? latestConv.getMessageCount()
                : 0) + 1;
        requireConversationMapper().update(
                null,
                new LambdaUpdateWrapper<ChatConversationDO>()
                        .eq(ChatConversationDO::getId, conversationId)
                        .set(ChatConversationDO::getLastMessageAt, finishedAt)
                        .set(ChatConversationDO::getUpdatedAt, finishedAt)
                        .set(ChatConversationDO::getMessageCount, nextCount));

        return assistantMsg.getId();
    }

    /**
     * 落库轮次终态、Token 用量与耗时，释放 {@code uk_turn_active} 活跃闸门。
     *
     * @param turnId           轮次 ID
     * @param finalStatus      终态枚举
     * @param promptTokens     输入总 Token
     * @param completionTokens 输出总 Token
     * @param usageDetail      分槽位用量明细
     * @param toolCallCount    工具调用次数
     * @param elapsedMs        总耗时（毫秒）
     * @param errorCode        错误码（正常完成为 null）
     * @param finishedAt       完成时间
     */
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

        requireTurnMapper().update(
                null,
                new LambdaUpdateWrapper<ChatTurnDO>()
                        .eq(ChatTurnDO::getId, turnId)
                        .set(ChatTurnDO::getStatus, finalStatus.getCode())
                        .set(ChatTurnDO::getPromptTokens, promptTokens)
                        .set(ChatTurnDO::getCompletionTokens, completionTokens)
                        .set(ChatTurnDO::getUsageDetail, usageDetail, JSONB_TYPE_HANDLER_MAPPING)
                        .set(ChatTurnDO::getToolCallCount, toolCallCount)
                        .set(ChatTurnDO::getElapsedMs, elapsedMs)
                        .set(ChatTurnDO::getErrorCode, errorCode)
                        .set(ChatTurnDO::getFinishedAt, finishedAt));
    }

    /**
     * 立即将活跃中的轮次更新为 {@code STOPPED} 以释放同会话并发锁。
     *
     * @param turnId 轮次 ID
     * @param now    当前时间
     */
    public void markActiveTurnStopped(Long turnId, OffsetDateTime now) {
        requireTurnMapper().update(
                null,
                new LambdaUpdateWrapper<ChatTurnDO>()
                        .eq(ChatTurnDO::getId, turnId)
                        .in(ChatTurnDO::getStatus, TurnStatusEnum.activeStatusCodes())
                        .set(ChatTurnDO::getStatus, TurnStatusEnum.STOPPED.getCode())
                        .set(ChatTurnDO::getFinishedAt, now));
    }

    /**
     * 更新轮次最后事件序号水位。
     *
     * @param turnId  轮次 ID
     * @param lastSeq 最终序号
     */
    public void updateLastSeq(Long turnId, int lastSeq) {
        requireTurnMapper().update(
                null,
                new LambdaUpdateWrapper<ChatTurnDO>()
                        .eq(ChatTurnDO::getId, turnId)
                        .set(ChatTurnDO::getLastSeq, lastSeq));
    }

    /**
     * 校验轮次存在且归属指定用户。
     *
     * @param userId 当前用户 ID
     * @param turnId 轮次 ID
     * @return 轮次实体
     */
    public ChatTurnDO requireOwnedTurn(Long userId, Long turnId) {
        if (turnId == null || turnId <= 0L) {
            throw ApiException.badRequest("轮次 ID 非法");
        }
        ChatTurnDO turnDO = requireTurnMapper().selectById(turnId);
        if (turnDO == null) {
            throw ApiException.notFound("轮次不存在：" + turnId);
        }
        if (!Objects.equals(userId, turnDO.getUserId())) {
            throw ApiException.forbidden("无权访问轮次：" + turnId);
        }
        return turnDO;
    }

    /**
     * 判断当前轮次是否为会话首轮（用于派生会话首轮注入 {@code seed_context}）。
     *
     * @param conv          会话实体
     * @param currentTurnId 当前轮次 ID
     * @return 首轮且存在派生摘要时返回 {@code true}
     */
    public boolean shouldInjectSeedContext(ChatConversationDO conv, Long currentTurnId) {
        if (conv.getSeedContext() == null || conv.getSeedContext().isBlank()) {
            return false;
        }
        Long priorTurns = requireTurnMapper().selectCount(
                new LambdaQueryWrapper<ChatTurnDO>()
                        .eq(ChatTurnDO::getConversationId, conv.getId())
                        .lt(ChatTurnDO::getId, currentTurnId));
        return priorTurns == null || priorTurns == 0L;
    }

    /**
     * 异步安全记录工具调用审计日志。
     *
     * @param turn        所属轮次实体
     * @param source      调用来源
     * @param callId      调用 ID
     * @param toolName    工具名
     * @param args        入参
     * @param status      状态枚举
     * @param outputChars 输出字符数
     * @param offloaded   是否截断/卸载
     * @param exitCode    退出码
     * @param costMs      耗时
     * @param errorMsg    错误摘要
     */
    public void saveToolCallLog(
            ChatTurnDO turn,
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
        if (toolCallLogMapper == null) {
            return;
        }
        try {
            ToolCallLogDO entry = new ToolCallLogDO();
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
        return content.length() > ChatConsts.MAX_TEXT_PREVIEW_LENGTH
                ? content.substring(0, ChatConsts.MAX_TEXT_PREVIEW_LENGTH)
                : content;
    }

    private static String resolveUpdatedTitle(String currentTitle, String content) {
        if (currentTitle != null && !currentTitle.isBlank()
                && !ChatConsts.DEFAULT_CONVERSATION_TITLE.equals(currentTitle)) {
            return currentTitle;
        }
        String snippet = content.trim().replaceAll("\\s+", " ");
        return snippet.length() > ChatConsts.AUTO_TITLE_SNIPPET_LENGTH
                ? snippet.substring(0, ChatConsts.AUTO_TITLE_SNIPPET_LENGTH)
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

    private ChatConversationMapper requireConversationMapper() {
        if (conversationMapper == null) {
            throw new IllegalStateException("ChatConversationMapper 不可用");
        }
        return conversationMapper;
    }

    private ChatTurnMapper requireTurnMapper() {
        if (turnMapper == null) {
            throw new IllegalStateException("ChatTurnMapper 不可用");
        }
        return turnMapper;
    }

    private ChatMessageMapper requireMessageMapper() {
        if (messageMapper == null) {
            throw new IllegalStateException("ChatMessageMapper 不可用");
        }
        return messageMapper;
    }
}
