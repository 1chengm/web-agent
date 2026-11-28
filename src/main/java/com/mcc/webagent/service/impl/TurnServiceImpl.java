package com.mcc.webagent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.mode.AgentModeHandler;
import com.mcc.webagent.agent.mode.AgentModeRegistry;
import com.mcc.webagent.agent.mode.TurnExecutionContext;
import com.mcc.webagent.agent.mode.TurnExecutionHandle;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.FinishReasonEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.VisualSelectionContextManager;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.dto.VisualSelectionDTO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.request.EditLastTurnRequest;
import com.mcc.webagent.model.request.SubmitTurnRequest;
import com.mcc.webagent.model.vo.StopTurnVO;
import com.mcc.webagent.model.vo.SubmitTurnVO;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.service.TurnEventService;
import com.mcc.webagent.service.TurnService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@link TurnService} 默认实现：通过 {@link TurnPersistenceManager} 与 {@link AgentStateManager}
 * 解耦数据持久化与 AgentScope 状态水位管理，支持普通对话轮次提交与最后一条提问回滚重答。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
public class TurnServiceImpl implements TurnService {

    private static final Logger logger = LoggerFactory.getLogger(TurnServiceImpl.class);
    private static final String PARAM_AFTER = "after";

    private final WebAgentProperties properties;
    private final ConversationService conversationService;
    private final SiteService siteService;
    private final AgentModeRegistry modeRegistry;
    private final ModelFactory modelFactory;
    private final TurnEventService turnEventService;
    private final TurnPersistenceManager persistenceManager;
    private final AgentStateManager agentStateManager;
    private final VisualSelectionContextManager visualSelectionContextManager;
    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper jackson2;
    @Qualifier("turnExecutor")
    private final ExecutorService turnExecutor;

    private final Map<Long, ActiveTurnState> activeTurns = new ConcurrentHashMap<>(32);

    private static final class ActiveTurnState {
        final AtomicBoolean stopRequested = new AtomicBoolean(false);
        final AtomicBoolean finalized = new AtomicBoolean(false);
        final AtomicReference<TurnExecutionHandle> handleRef = new AtomicReference<>();

        void setHandle(TurnExecutionHandle handle) {
            handleRef.set(handle);
            if (stopRequested.get() && handle != null) {
                handle.interrupt();
            }
        }

        void requestStop() {
            stopRequested.set(true);
            TurnExecutionHandle handle = handleRef.get();
            if (handle != null) {
                handle.interrupt();
            }
        }
    }

    @Override
    public SubmitTurnVO submitTurn(Long userId, SubmitTurnRequest request) {
        if (request == null || request.getConversationId() == null) {
            throw BusinessException.badRequest("conversationId 与 content 为必填参数");
        }
        validateContent(request.getContent());

        ConversationDTO convDTO = conversationService.requireOwnedConversation(userId, request.getConversationId());
        AgentModeEnum mode = resolveMode(convDTO);
        AgentModeHandler handler = modeRegistry.requireHandler(mode);
        List<Long> boundAttachments = persistenceManager.validateAndBindUploadAttachments(
                userId, convDTO.getId(), request.getAttachmentIds());
        List<VisualSelectionDTO> sanitizedSelections = visualSelectionContextManager != null
                ? visualSelectionContextManager.sanitize(request.getSelections())
                : Collections.emptyList();
        boolean enableThinking = request.getEnableThinking() == null || request.getEnableThinking();
        boolean enableWebSearch = Boolean.TRUE.equals(request.getEnableWebSearch());
        return launchTurn(
                userId, convDTO, mode, handler, request.getContent(),
                boundAttachments, sanitizedSelections, enableThinking, enableWebSearch);
    }

    @Override
    public SubmitTurnVO editLastTurn(Long userId, EditLastTurnRequest request) {
        if (request == null || request.getConversationId() == null) {
            throw BusinessException.badRequest("conversationId 与 content 为必填参数");
        }
        validateContent(request.getContent());

        ConversationDTO convDTO = conversationService.requireOwnedConversation(userId, request.getConversationId());
        AgentModeEnum mode = resolveMode(convDTO);
        AgentModeHandler handler = modeRegistry.requireHandler(mode);

        if (persistenceManager.hasActiveTurn(convDTO.getId())) {
            throw BusinessException.of(ErrorCodeEnum.TURN_ACTIVE_CONFLICT);
        }

        ChatMessagePO lastUserMsg = persistenceManager.findLastUserMessage(convDTO.getId());
        if (lastUserMsg == null) {
            throw BusinessException.badRequest("当前会话没有可编辑的用户提问");
        }
        if (request.getMessageId() != null
                && request.getMessageId() > 0L
                && !Objects.equals(lastUserMsg.getId(), request.getMessageId())) {
            throw BusinessException.badRequest("仅支持编辑最后一条用户提问并重新回答");
        }

        List<VisualSelectionDTO> inheritedSelections = visualSelectionContextManager != null
                ? visualSelectionContextManager.fromMessageBlocks(lastUserMsg.getBlocks())
                : Collections.emptyList();
        List<Long> inheritedAttachmentIds =
                persistenceManager.extractAttachmentIdsFromBlocks(lastUserMsg.getBlocks());

        Integer beforeContextSize = null;
        if (lastUserMsg.getTurnId() != null) {
            ChatTurnPO prevTurn = persistenceManager.findTurnById(lastUserMsg.getTurnId());
            if (prevTurn != null) {
                beforeContextSize = prevTurn.getBeforeContextSize();
            }
        }
        List<ChatMessagePO> remainingMessages =
                persistenceManager.listMessagesBefore(convDTO.getId(), lastUserMsg.getId());

        agentStateManager.rewindStateBeforeLastTurn(
                userId,
                convDTO.getSessionId(),
                beforeContextSize,
                remainingMessages);
        handler.evictStateCache(userId, convDTO.getSessionId());
        persistenceManager.rewindMessagesFrom(convDTO, lastUserMsg.getId());

        boolean enableThinking = request.getEnableThinking() == null || request.getEnableThinking();
        boolean enableWebSearch = Boolean.TRUE.equals(request.getEnableWebSearch());
        return launchTurn(
                userId, convDTO, mode, handler, request.getContent(),
                inheritedAttachmentIds, inheritedSelections, enableThinking, enableWebSearch);
    }

    @Override
    public SseEmitter subscribeEvents(Long userId, Long turnId, String lastEventIdHeader, String afterQuery) {
        ChatTurnPO turnPO = persistenceManager.requireOwnedTurn(userId, turnId);
        int afterSeq = parseCursor(lastEventIdHeader, afterQuery);
        boolean terminal = TurnStatusEnum.isTerminalStatus(turnPO.getStatus()) && !activeTurns.containsKey(turnId);
        return turnEventService.subscribe(turnId, afterSeq, terminal);
    }

    @Override
    public StopTurnVO stopTurn(Long userId, Long turnId) {
        ChatTurnPO turnPO = persistenceManager.requireOwnedTurn(userId, turnId);
        if (TurnStatusEnum.isTerminalStatus(turnPO.getStatus())) {
            return new StopTurnVO(turnId, turnPO.getStatus());
        }

        ActiveTurnState state = activeTurns.get(turnId);
        if (state != null) {
            state.requestStop();
        }

        OffsetDateTime now = OffsetDateTime.now();
        persistenceManager.markActiveTurnStopped(turnId, now);

        if (state == null) {
            finalizeOrphanedTurn(turnPO, now);
        }
        return new StopTurnVO(turnId, TurnStatusEnum.STOPPED.getCode());
    }

    public static int parseCursor(String lastEventIdHeader, String afterQuery) {
        int headerVal = parseOptionalNonNegativeInt(lastEventIdHeader, HttpHeaderConstant.LAST_EVENT_ID);
        int queryVal = parseOptionalNonNegativeInt(afterQuery, PARAM_AFTER);
        return Math.max(headerVal, queryVal);
    }

    private SubmitTurnVO launchTurn(
            Long userId,
            ConversationDTO convDTO,
            AgentModeEnum mode,
            AgentModeHandler handler,
            String content,
            List<Long> attachmentIds,
            List<VisualSelectionDTO> selections,
            boolean enableThinking,
            boolean enableWebSearch) {

        OffsetDateTime now = OffsetDateTime.now();
        ModelSlotEnum preferredSlot = handler.primaryModelSlot() != null ? handler.primaryModelSlot() : ModelSlotEnum.CHAT;
        ModelSlotEnum effectiveSlot = modelFactory.hasSlot(preferredSlot) ? preferredSlot : ModelSlotEnum.CHAT;
        String modelId = modelFactory.hasSlot(effectiveSlot) ? modelFactory.getModelName(effectiveSlot) : null;
        int beforeContextSize = agentStateManager.getContextSize(userId, convDTO.getSessionId());
        ChatTurnPO turnPO = persistenceManager.insertRunningTurn(
                convDTO.getId(), userId, mode, modelId, beforeContextSize, now);

        Long siteId = resolveOrCreateSiteId(mode, userId, convDTO);
        Map<String, Object> attachmentBlock = (attachmentIds != null && !attachmentIds.isEmpty())
                ? persistenceManager.buildAttachmentBlock(attachmentIds)
                : null;
        if (attachmentBlock != null && attachmentBlock.isEmpty()) {
            attachmentBlock = null;
        }
        Map<String, Object> selectionBlock = (visualSelectionContextManager != null && selections != null && !selections.isEmpty())
                ? visualSelectionContextManager.toMessageBlock(selections)
                : null;
        if (attachmentBlock != null && selectionBlock != null) {
            persistenceManager.saveUserMessageAndTouchConversation(
                    convDTO, turnPO.getId(), content, List.of(attachmentBlock, selectionBlock), now);
        } else if (attachmentBlock != null) {
            persistenceManager.saveUserMessageAndTouchConversation(
                    convDTO, turnPO.getId(), content, List.of(attachmentBlock), now);
        } else if (selectionBlock != null) {
            persistenceManager.saveUserMessageAndTouchConversation(
                    convDTO, turnPO.getId(), content, selectionBlock, now);
        } else {
            persistenceManager.saveUserMessageAndTouchConversation(convDTO, turnPO.getId(), content, now);
        }

        int startSeq = publishTurnStartFrame(turnPO.getId(), convDTO.getId(), mode);
        turnPO.setLastSeq(startSeq);

        ActiveTurnState state = new ActiveTurnState();
        activeTurns.put(turnPO.getId(), state);
        List<Long> safeAttachments = attachmentIds != null ? List.copyOf(attachmentIds) : Collections.emptyList();
        List<VisualSelectionDTO> safeSelections = selections != null ? List.copyOf(selections) : Collections.emptyList();
        turnExecutor.submit(() -> runTurnAsync(
                convDTO, turnPO, mode, handler, siteId, content, safeAttachments, safeSelections,
                enableThinking, enableWebSearch, state));

        return new SubmitTurnVO(turnPO.getId(), TurnStatusEnum.RUNNING.getCode());
    }

    private AgentModeEnum resolveMode(ConversationDTO convDTO) {
        return AgentModeEnum.fromCode(convDTO.getMode())
                .orElseThrow(() -> BusinessException.badRequest("不支持的会话模式：" + convDTO.getMode()));
    }

    private void validateContent(String content) {
        if (content == null || content.isBlank()) {
            throw BusinessException.badRequest("消息内容不能为空");
        }
        int maxLen = properties.getTurn().getMaxContentLength() > 0
                ? properties.getTurn().getMaxContentLength()
                : ChatConstant.DEFAULT_MAX_CONTENT_LENGTH;
        if (content.length() > maxLen) {
            throw BusinessException.badRequest("消息内容超出最大长度限制（" + maxLen + "）");
        }
    }

    private Long resolveOrCreateSiteId(AgentModeEnum mode, Long userId, ConversationDTO convDTO) {
        if (mode != AgentModeEnum.WEB_APP) {
            return null;
        }
        SiteDTO siteDTO = siteService.findByConversationId(convDTO.getId());
        if (siteDTO == null) {
            siteDTO = siteService.createForConversation(userId, convDTO.getId(), convDTO.getTitle());
        }
        return siteDTO.getId();
    }

    private int publishTurnStartFrame(Long turnId, Long conversationId, AgentModeEnum mode) {
        Map<String, Object> startPayload = new LinkedHashMap<>(4);
        startPayload.put("turnId", turnId);
        startPayload.put("conversationId", conversationId);
        startPayload.put("mode", mode.getCode());
        return turnEventService.publish(turnId, SseEventTypeEnum.TURN_START, startPayload);
    }

    private void runTurnAsync(
            ConversationDTO convDTO,
            ChatTurnPO turnPO,
            AgentModeEnum mode,
            AgentModeHandler handler,
            Long siteId,
            String content,
            List<Long> attachmentIds,
            List<VisualSelectionDTO> selections,
            boolean enableThinking,
            boolean enableWebSearch,
            ActiveTurnState state) {

        long startMs = System.currentTimeMillis();
        AgentEventMapper mapper = new AgentEventMapper(
                turnPO.getId(),
                turnEventService,
                jackson2,
                (source, callId, toolName, args, status, outputChars, offloaded, exitCode, costMs, errorMsg) ->
                        persistenceManager.saveToolCallLog(
                                turnPO, source, callId, toolName, args, status,
                                outputChars, offloaded, exitCode, costMs, errorMsg));

        TurnStatusEnum finalStatus = TurnStatusEnum.DONE;
        FinishReasonEnum finishReason = FinishReasonEnum.STOP;
        String errorCode = null;

        try {
            TurnExecutionContext execCtx = new TurnExecutionContext(
                    turnPO.getUserId(), convDTO.getId(), turnPO.getId(), convDTO.getSessionId(),
                    mode, siteId, content, attachmentIds, selections, enableThinking, enableWebSearch,
                    mapper, state.stopRequested);
            handler.execute(execCtx, state::setHandle);
            if (state.stopRequested.get()) {
                finalStatus = TurnStatusEnum.STOPPED;
                finishReason = FinishReasonEnum.INTERRUPTED;
            }
        } catch (Exception e) {
            if (state.stopRequested.get()) {
                finalStatus = TurnStatusEnum.STOPPED;
                finishReason = FinishReasonEnum.INTERRUPTED;
            } else {
                logger.error("轮次执行异常，turnId={}, mode={}, error={}",
                        turnPO.getId(), mode.getCode(), e.getMessage(), e);
                finalStatus = TurnStatusEnum.ERROR;
                finishReason = FinishReasonEnum.ERROR;
                errorCode = e.getClass().getSimpleName();
                mapper.emitStatus(EventSourceEnum.MAIN,
                        "执行出错：" + (e.getMessage() != null ? e.getMessage() : "Execution failed"));
            }
        } finally {
            finalizeTurn(convDTO, turnPO, mapper, startMs, finalStatus, finishReason, errorCode, state);
        }
    }

    private void finalizeTurn(
            ConversationDTO convDTO,
            ChatTurnPO turnPO,
            AgentEventMapper mapper,
            long startMs,
            TurnStatusEnum finalStatus,
            FinishReasonEnum finishReason,
            String errorCode,
            ActiveTurnState state) {

        if (!state.finalized.compareAndSet(false, true)) {
            return;
        }
        try {
            long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
            Map<String, Object> usageFrame = mapper.usageAccumulator().toUsageFrameData(elapsedMs);
            turnEventService.publish(turnPO.getId(), SseEventTypeEnum.USAGE, usageFrame);

            List<Map<String, Object>> blocks = mapper.snapshotBlocks();
            OffsetDateTime finishedAt = OffsetDateTime.now();
            Long assistantMsgId = persistenceManager.saveAssistantMessageAndTouchConversation(
                    convDTO.getId(), turnPO.getId(), blocks, mapper.textPreview(), finishReason, finishedAt);

            int afterContextSize = agentStateManager.getContextSize(turnPO.getUserId(), convDTO.getSessionId());
            persistenceManager.finalizeTurnRecord(
                    turnPO.getId(),
                    finalStatus,
                    mapper.usageAccumulator().totalPromptTokens(),
                    mapper.usageAccumulator().totalCompletionTokens(),
                    mapper.usageAccumulator().detailMap(),
                    mapper.toolCallCount(),
                    elapsedMs,
                    errorCode,
                    afterContextSize,
                    finishedAt);

            int lastSeq = publishTurnEndFrame(turnPO.getId(), assistantMsgId, finishReason);
            persistenceManager.updateLastSeq(turnPO.getId(), lastSeq);
        } catch (Exception e) {
            logger.error("轮次终态落库失败，turnId={}, error={}", turnPO.getId(), e.getMessage(), e);
        } finally {
            activeTurns.remove(turnPO.getId());
            turnEventService.completeTurn(turnPO.getId());
        }
    }

    private void finalizeOrphanedTurn(ChatTurnPO turnPO, OffsetDateTime now) {
        Long msgId = persistenceManager.saveAssistantMessageAndTouchConversation(
                turnPO.getConversationId(),
                turnPO.getId(),
                Collections.emptyList(),
                "",
                FinishReasonEnum.INTERRUPTED,
                now);
        int lastSeq = publishTurnEndFrame(turnPO.getId(), msgId, FinishReasonEnum.INTERRUPTED);
        persistenceManager.updateLastSeq(turnPO.getId(), lastSeq);
        turnEventService.completeTurn(turnPO.getId());
    }

    private int publishTurnEndFrame(Long turnId, Long messageId, FinishReasonEnum finishReason) {
        Map<String, Object> endData = new LinkedHashMap<>(4);
        endData.put("messageId", messageId);
        endData.put("finishReason", finishReason.getCode());
        return turnEventService.publish(turnId, SseEventTypeEnum.TURN_END, endData);
    }

    private static int parseOptionalNonNegativeInt(String raw, String paramName) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            if (val < 0) {
                throw BusinessException.badRequest(paramName + " 必须大于等于 0");
            }
            return val;
        } catch (NumberFormatException e) {
            throw BusinessException.badRequest(paramName + " 必须为非负整数");
        }
    }
}
