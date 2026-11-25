package com.mcc.webagent.chat.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.mode.AgentModeHandler;
import com.mcc.webagent.agent.mode.AgentModeRegistry;
import com.mcc.webagent.agent.mode.TurnExecutionContext;
import com.mcc.webagent.agent.mode.TurnExecutionHandle;
import com.mcc.webagent.chat.dto.SubmitTurnDTO;
import com.mcc.webagent.chat.entity.ChatConversationDO;
import com.mcc.webagent.chat.entity.ChatTurnDO;
import com.mcc.webagent.chat.manager.TurnPersistenceManager;
import com.mcc.webagent.chat.service.ConversationService;
import com.mcc.webagent.chat.service.TurnEventService;
import com.mcc.webagent.chat.service.TurnService;
import com.mcc.webagent.chat.vo.StopTurnVO;
import com.mcc.webagent.chat.vo.SubmitTurnVO;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.constant.ChatConsts;
import com.mcc.webagent.common.constant.HttpHeaderConsts;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.FinishReasonEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.site.SiteService;
import com.mcc.webagent.site.entity.SiteDO;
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
    private final ObjectMapper jackson2;
    private final ExecutorService turnExecutor;

    private final Map<Long, ActiveTurnState> activeTurns = new ConcurrentHashMap<>(32);

    /**
     * 运行中轮次的内存中断与终态幂等控制状态。
     */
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

    public TurnServiceImpl(
            WebAgentProperties properties,
            ConversationService conversationService,
            SiteService siteService,
            AgentModeRegistry modeRegistry,
            ModelFactory modelFactory,
            TurnEventService turnEventService,
            TurnPersistenceManager persistenceManager,
            @Qualifier("jackson2ObjectMapper") ObjectMapper jackson2,
            @Qualifier("turnExecutor") ExecutorService turnExecutor) {
        this.properties = properties;
        this.conversationService = conversationService;
        this.siteService = siteService;
        this.modeRegistry = modeRegistry;
        this.modelFactory = modelFactory;
        this.turnEventService = turnEventService;
        this.persistenceManager = persistenceManager;
        this.jackson2 = jackson2;
        this.turnExecutor = turnExecutor;
    }

    @Override
    public SubmitTurnVO submitTurn(Long userId, SubmitTurnDTO request) {
        validateSubmitRequest(request);

        ChatConversationDO convDO = conversationService.requireOwnedConversation(userId, request.getConversationId());
        AgentModeEnum mode = AgentModeEnum.fromCode(convDO.getMode())
                .orElseThrow(() -> ApiException.badRequest("不支持的会话模式：" + convDO.getMode()));
        AgentModeHandler handler = modeRegistry.requireHandler(mode);

        OffsetDateTime now = OffsetDateTime.now();
        String modelId = modelFactory.hasSlot(ModelSlotEnum.CHAT) ? modelFactory.getModelName(ModelSlotEnum.CHAT) : null;
        // 先插入 RUNNING 轮次触发 uk_turn_active 唯一校验，避免并发冲突留下孤立用户消息
        ChatTurnDO turnDO = persistenceManager.insertRunningTurn(convDO.getId(), userId, mode, modelId, now);

        Long siteId = resolveOrCreateSiteId(mode, userId, convDO);
        persistenceManager.saveUserMessageAndTouchConversation(convDO, turnDO.getId(), request.getContent(), now);

        int startSeq = publishTurnStartFrame(turnDO.getId(), convDO.getId(), mode);
        turnDO.setLastSeq(startSeq);

        ActiveTurnState state = new ActiveTurnState();
        activeTurns.put(turnDO.getId(), state);
        turnExecutor.submit(() -> runTurnAsync(convDO, turnDO, mode, handler, siteId, request.getContent(), state));

        return new SubmitTurnVO(turnDO.getId(), TurnStatusEnum.RUNNING.getCode());
    }

    @Override
    public SseEmitter subscribeEvents(Long userId, Long turnId, String lastEventIdHeader, String afterQuery) {
        ChatTurnDO turnDO = persistenceManager.requireOwnedTurn(userId, turnId);
        int afterSeq = parseCursor(lastEventIdHeader, afterQuery);
        boolean terminal = TurnStatusEnum.isTerminalStatus(turnDO.getStatus()) && !activeTurns.containsKey(turnId);
        return turnEventService.subscribe(turnId, afterSeq, terminal);
    }

    @Override
    public StopTurnVO stopTurn(Long userId, Long turnId) {
        ChatTurnDO turnDO = persistenceManager.requireOwnedTurn(userId, turnId);
        if (TurnStatusEnum.isTerminalStatus(turnDO.getStatus())) {
            return new StopTurnVO(turnId, turnDO.getStatus());
        }

        ActiveTurnState state = activeTurns.get(turnId);
        if (state != null) {
            state.requestStop();
        }

        OffsetDateTime now = OffsetDateTime.now();
        persistenceManager.markActiveTurnStopped(turnId, now);

        if (state == null) {
            finalizeOrphanedTurn(turnDO, now);
        }
        return new StopTurnVO(turnId, TurnStatusEnum.STOPPED.getCode());
    }

    /**
     * 解析并校验 SSE 断线续传游标（{@code Last-Event-ID} 与 {@code ?after=} 取较大值）。
     *
     * @param lastEventIdHeader 请求头游标
     * @param afterQuery        查询参数游标
     * @return 非负整数游标
     */
    public static int parseCursor(String lastEventIdHeader, String afterQuery) {
        int headerVal = parseOptionalNonNegativeInt(lastEventIdHeader, HttpHeaderConsts.LAST_EVENT_ID);
        int queryVal = parseOptionalNonNegativeInt(afterQuery, PARAM_AFTER);
        return Math.max(headerVal, queryVal);
    }

    private void validateSubmitRequest(SubmitTurnDTO request) {
        if (request == null || request.getConversationId() == null) {
            throw ApiException.badRequest("conversationId 与 content 为必填参数");
        }
        String content = request.getContent();
        if (content == null || content.isBlank()) {
            throw ApiException.badRequest("消息内容不能为空");
        }
        int maxLen = properties.getTurn().getMaxContentLength() > 0
                ? properties.getTurn().getMaxContentLength()
                : ChatConsts.DEFAULT_MAX_CONTENT_LENGTH;
        if (content.length() > maxLen) {
            throw ApiException.badRequest("消息内容超出最大长度限制（" + maxLen + "）");
        }
    }

    private Long resolveOrCreateSiteId(AgentModeEnum mode, Long userId, ChatConversationDO convDO) {
        if (mode != AgentModeEnum.WEB_APP) {
            return null;
        }
        SiteDO siteDO = siteService.findByConversationId(convDO.getId());
        if (siteDO == null) {
            siteDO = siteService.createForConversation(userId, convDO.getId(), convDO.getTitle());
        }
        return siteDO.getId();
    }

    private int publishTurnStartFrame(Long turnId, Long conversationId, AgentModeEnum mode) {
        Map<String, Object> startPayload = new LinkedHashMap<>(4);
        startPayload.put("turnId", turnId);
        startPayload.put("conversationId", conversationId);
        startPayload.put("mode", mode.getCode());
        return turnEventService.publish(turnId, SseEventTypeEnum.TURN_START, startPayload);
    }

    private void runTurnAsync(
            ChatConversationDO convDO,
            ChatTurnDO turnDO,
            AgentModeEnum mode,
            AgentModeHandler handler,
            Long siteId,
            String content,
            ActiveTurnState state) {

        long startMs = System.currentTimeMillis();
        AgentEventMapper mapper = new AgentEventMapper(
                turnDO.getId(),
                turnEventService,
                jackson2,
                (source, callId, toolName, args, status, outputChars, offloaded, exitCode, costMs, errorMsg) ->
                        persistenceManager.saveToolCallLog(
                                turnDO, source, callId, toolName, args, status,
                                outputChars, offloaded, exitCode, costMs, errorMsg));

        boolean injectSeed = persistenceManager.shouldInjectSeedContext(convDO, turnDO.getId());
        TurnStatusEnum finalStatus = TurnStatusEnum.DONE;
        FinishReasonEnum finishReason = FinishReasonEnum.STOP;
        String errorCode = null;

        try {
            TurnExecutionContext execCtx = new TurnExecutionContext(
                    turnDO.getUserId(), convDO.getId(), turnDO.getId(), convDO.getSessionId(),
                    mode, siteId, content, convDO.getSeedContext(), injectSeed, mapper, state.stopRequested);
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
                        turnDO.getId(), mode.getCode(), e.getMessage(), e);
                finalStatus = TurnStatusEnum.ERROR;
                finishReason = FinishReasonEnum.ERROR;
                errorCode = e.getClass().getSimpleName();
                mapper.emitStatus(EventSourceEnum.MAIN,
                        "执行出错：" + (e.getMessage() != null ? e.getMessage() : "Execution failed"));
            }
        } finally {
            finalizeTurn(convDO, turnDO, mapper, startMs, finalStatus, finishReason, errorCode, state);
        }
    }

    private void finalizeTurn(
            ChatConversationDO convDO,
            ChatTurnDO turnDO,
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
            turnEventService.publish(turnDO.getId(), SseEventTypeEnum.USAGE, usageFrame);

            List<Map<String, Object>> blocks = mapper.snapshotBlocks();
            OffsetDateTime finishedAt = OffsetDateTime.now();
            Long assistantMsgId = persistenceManager.saveAssistantMessageAndTouchConversation(
                    convDO.getId(), turnDO.getId(), blocks, mapper.textPreview(), finishReason, finishedAt);

            // 先释放 uk_turn_active 活跃锁再推 turn_end，确保客户端收到结束帧后立即可发下一轮
            persistenceManager.finalizeTurnRecord(
                    turnDO.getId(),
                    finalStatus,
                    mapper.usageAccumulator().totalPromptTokens(),
                    mapper.usageAccumulator().totalCompletionTokens(),
                    mapper.usageAccumulator().detailMap(),
                    mapper.toolCallCount(),
                    elapsedMs,
                    errorCode,
                    finishedAt);

            int lastSeq = publishTurnEndFrame(turnDO.getId(), assistantMsgId, finishReason);
            persistenceManager.updateLastSeq(turnDO.getId(), lastSeq);
        } catch (Exception e) {
            logger.error("轮次终态落库失败，turnId={}, error={}", turnDO.getId(), e.getMessage(), e);
        } finally {
            activeTurns.remove(turnDO.getId());
            turnEventService.completeTurn(turnDO.getId());
        }
    }

    private void finalizeOrphanedTurn(ChatTurnDO turnDO, OffsetDateTime now) {
        Long msgId = persistenceManager.saveAssistantMessageAndTouchConversation(
                turnDO.getConversationId(),
                turnDO.getId(),
                Collections.emptyList(),
                "",
                FinishReasonEnum.INTERRUPTED,
                now);
        int lastSeq = publishTurnEndFrame(turnDO.getId(), msgId, FinishReasonEnum.INTERRUPTED);
        persistenceManager.updateLastSeq(turnDO.getId(), lastSeq);
        turnEventService.completeTurn(turnDO.getId());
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
                throw ApiException.badRequest(paramName + " 必须大于等于 0");
            }
            return val;
        } catch (NumberFormatException e) {
            throw ApiException.badRequest(paramName + " 必须为非负整数");
        }
    }
}
