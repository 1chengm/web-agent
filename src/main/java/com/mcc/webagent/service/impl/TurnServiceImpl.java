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
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.FinishReasonEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.po.ChatTurnPO;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@link TurnService} 默认实现：通过 {@link TurnPersistenceManager} 解耦数据持久化，
 * 依赖 {@link TurnStatusEnum} 与 {@link FinishReasonEnum} 管理完整轮次状态机。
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
        validateSubmitRequest(request);

        ConversationDTO convDTO = conversationService.requireOwnedConversation(userId, request.getConversationId());
        AgentModeEnum mode = AgentModeEnum.fromCode(convDTO.getMode())
                .orElseThrow(() -> BusinessException.badRequest("不支持的会话模式：" + convDTO.getMode()));
        AgentModeHandler handler = modeRegistry.requireHandler(mode);

        OffsetDateTime now = OffsetDateTime.now();
        String modelId = modelFactory.hasSlot(ModelSlotEnum.CHAT) ? modelFactory.getModelName(ModelSlotEnum.CHAT) : null;
        ChatTurnPO turnPO = persistenceManager.insertRunningTurn(convDTO.getId(), userId, mode, modelId, now);

        Long siteId = resolveOrCreateSiteId(mode, userId, convDTO);
        persistenceManager.saveUserMessageAndTouchConversation(convDTO, turnPO.getId(), request.getContent(), now);

        int startSeq = publishTurnStartFrame(turnPO.getId(), convDTO.getId(), mode);
        turnPO.setLastSeq(startSeq);

        ActiveTurnState state = new ActiveTurnState();
        activeTurns.put(turnPO.getId(), state);
        turnExecutor.submit(() -> runTurnAsync(convDTO, turnPO, mode, handler, siteId, request.getContent(), state));

        return new SubmitTurnVO(turnPO.getId(), TurnStatusEnum.RUNNING.getCode());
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

    private void validateSubmitRequest(SubmitTurnRequest request) {
        if (request == null || request.getConversationId() == null) {
            throw BusinessException.badRequest("conversationId 与 content 为必填参数");
        }
        String content = request.getContent();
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

        boolean injectSeed = persistenceManager.shouldInjectSeedContext(convDTO, turnPO.getId());
        TurnStatusEnum finalStatus = TurnStatusEnum.DONE;
        FinishReasonEnum finishReason = FinishReasonEnum.STOP;
        String errorCode = null;

        try {
            TurnExecutionContext execCtx = new TurnExecutionContext(
                    turnPO.getUserId(), convDTO.getId(), turnPO.getId(), convDTO.getSessionId(),
                    mode, siteId, content, convDTO.getSeedContext(), injectSeed, mapper, state.stopRequested);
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

            persistenceManager.finalizeTurnRecord(
                    turnPO.getId(),
                    finalStatus,
                    mapper.usageAccumulator().totalPromptTokens(),
                    mapper.usageAccumulator().totalCompletionTokens(),
                    mapper.usageAccumulator().detailMap(),
                    mapper.toolCallCount(),
                    elapsedMs,
                    errorCode,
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
