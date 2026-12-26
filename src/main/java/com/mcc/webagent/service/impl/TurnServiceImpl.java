package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.event.SseFramePayloads;
import com.mcc.webagent.agent.event.TurnCompletionCallback;
import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.agent.mode.AgentModeHandler;
import com.mcc.webagent.agent.mode.AgentModeRegistry;
import com.mcc.webagent.agent.mode.HarnessAgentExecutor;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.FinishReasonEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.QuotaResourceEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.QuotaBillingUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.QuotaFreezeResultDTO;
import com.mcc.webagent.model.dto.QuotaOperationDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.dto.VisualSelectionDTO;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.param.InternalSubmitTurnParam;
import com.mcc.webagent.model.param.TurnFinalizeParam;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.request.EditLastTurnRequest;
import com.mcc.webagent.model.request.SubmitTurnRequest;
import com.mcc.webagent.model.vo.StopTurnVO;
import com.mcc.webagent.model.vo.SubmitTurnVO;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.service.TurnEventService;
import com.mcc.webagent.service.TurnService;
import com.mcc.webagent.service.UserModelProviderService;
import com.mcc.webagent.service.UserQuotaService;
import com.mcc.webagent.service.VisualSelectionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link TurnService} 默认实现：
 * 专注轮次生命周期编排（提交、编辑重答、订阅、中断），将内存运行态委托给 {@link ActiveTurnRegistry}，
 * 产物终态提取收敛至 {@link TurnCompletionResult#fromBlocks}，并通过 {@code TurnLaunchSpec} 消除长参数列表。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TurnServiceImpl implements TurnService {

    private static final String PARAM_AFTER = "after";
    private static final String QUOTA_OVERDRAFT_STOP_MSG =
            "平台免费 Token 配额已用尽，已自动停止当前任务，可在设置中配置自有模型 API Key 继续使用";

    private final WebAgentProperties properties;
    private final ConversationService conversationService;
    private final SiteService siteService;
    private final AgentModeRegistry modeRegistry;
    private final HarnessAgentExecutor harnessAgentExecutor;
    private final ModelFactory modelFactory;
    private final TurnEventService turnEventService;
    private final TurnPersistenceManager persistenceManager;
    private final AgentStateManager agentStateManager;
    private final VisualSelectionService visualSelectionService;
    private final UserAccountManager userAccountManager;
    private final UserQuotaService userQuotaService;
    private final UserModelProviderService userModelProviderService;
    private final TransactionTemplate transactionTemplate;

    @Qualifier("turnExecutor")
    private final ExecutorService turnExecutor;

    private final ActiveTurnRegistry activeRegistry = new ActiveTurnRegistry();

    /**
     * 应用就绪后自愈清理进程重启残留的 RUNNING 孤儿轮次，并幂等释放其可能持有的配额预冻结。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void reconcileOrphanTurnsOnStartup() {
        List<ChatTurnPO> orphans = persistenceManager.reconcileOrphanTurnsReturning();
        if (userQuotaService == null || orphans == null || orphans.isEmpty()) {
            return;
        }
        for (ChatTurnPO orphan : orphans) {
            if (orphan == null || orphan.getId() == null || orphan.getUserId() == null) {
                continue;
            }
            try {
                userQuotaService.release(QuotaOperationDTO.builder()
                        .userId(orphan.getUserId())
                        .resourceCode(QuotaResourceEnum.LLM_TOKEN.getCode())
                        .bizNo(buildReleaseBizNo(orphan.getId()))
                        .freezeBizNo(buildFreezeBizNo(orphan.getId()))
                        .remark("进程重启孤儿轮次自愈释放预冻结")
                        .build());
            } catch (Exception e) {
                log.warn("启动自愈释放孤儿轮次预冻结失败，turnId={}, error={}", orphan.getId(), e.getMessage());
            }
        }
    }

    /**
     * 内部轮次启动不可变参数载体，替代 13~14 参私有方法透传。
     */
    private record TurnLaunchSpec(
            Long userId,
            ConversationDTO conversation,
            AgentModeEnum mode,
            AgentModeHandler handler,
            String content,
            List<Long> attachmentIds,
            List<VisualSelectionDTO> selections,
            Map<String, Object> senderBlock,
            boolean enableThinking,
            boolean enableWebSearch,
            String requestedModelRef,
            String promptPrefix,
            TurnCompletionCallback completionCallback,
            ChannelTaskWindowParam channelWindow) {
    }

    private record PreparedTurnLaunch(ChatTurnPO turnPO, QuotaFreezeResultDTO freezeResult) {
    }

    @Override
    public SubmitTurnVO submitTurn(Long userId, SubmitTurnRequest request) {
        if (request == null || request.getConversationId() == null) {
            throw BusinessException.badRequest("conversationId 与 content 为必填参数");
        }
        validateContent(request.getContent());

        ConversationDTO convDTO = conversationService.findOwnedConversation(userId, request.getConversationId());
        AgentModeEnum mode = resolveMode(convDTO);
        AgentModeHandler handler = modeRegistry.requireHandler(mode);
        List<Long> boundAttachments = persistenceManager.validateAndBindUploadAttachments(
                userId, convDTO.getId(), request.getAttachmentIds());
        List<VisualSelectionDTO> sanitizedSelections = visualSelectionService != null
                ? visualSelectionService.sanitize(request.getSelections())
                : Collections.emptyList();

        return launchTurn(new TurnLaunchSpec(
                userId, convDTO, mode, handler, request.getContent(),
                List.copyOf(boundAttachments), List.copyOf(sanitizedSelections), null,
                request.getEnableThinking() == null || request.getEnableThinking(),
                request.getEnableWebSearch() == null || request.getEnableWebSearch(),
                request.getModelRef(),
                null, null, null));
    }

    @Override
    public SubmitTurnVO submitInternalTurn(InternalSubmitTurnParam param) {
        if (param == null || param.getUserId() == null || param.getConversationId() == null) {
            throw BusinessException.badRequest("userId、conversationId 与 content 为必填参数");
        }
        validateContent(param.getContent());

        ConversationDTO convDTO = conversationService.findOwnedConversation(
                param.getUserId(), param.getConversationId());
        AgentModeEnum mode = resolveMode(convDTO);
        AgentModeHandler handler = modeRegistry.requireHandler(mode);
        Map<String, Object> senderBlock = persistenceManager.buildSenderBlock(
                param.getSenderLabel(), param.getSenderChannel());
        List<Long> boundAttachments = persistenceManager.validateAndBindUploadAttachments(
                param.getUserId(), convDTO.getId(), param.getAttachmentIds());

        return launchTurn(new TurnLaunchSpec(
                param.getUserId(), convDTO, mode, handler, param.getContent(),
                List.copyOf(boundAttachments), Collections.emptyList(), senderBlock,
                param.getEnableThinking() == null || param.getEnableThinking(),
                param.getEnableWebSearch() == null || param.getEnableWebSearch(),
                null,
                param.getPromptPrefix(), param.getCompletionCallback(), param.getChannelWindow()));
    }

    @Override
    public SubmitTurnVO editLastTurn(Long userId, EditLastTurnRequest request) {
        if (request == null || request.getConversationId() == null) {
            throw BusinessException.badRequest("conversationId 与 content 为必填参数");
        }
        validateContent(request.getContent());

        ConversationDTO convDTO = conversationService.findOwnedConversation(userId, request.getConversationId());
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

        List<VisualSelectionDTO> inheritedSelections = visualSelectionService != null
                ? visualSelectionService.fromMessageBlocks(lastUserMsg.getBlocks())
                : Collections.emptyList();
        List<Long> inheritedAttachmentIds = persistenceManager.extractAttachmentIdsFromBlocks(lastUserMsg.getBlocks());

        rewindConversationBeforeMessage(convDTO, handler, lastUserMsg);

        return launchTurn(new TurnLaunchSpec(
                userId, convDTO, mode, handler, request.getContent(),
                List.copyOf(inheritedAttachmentIds), List.copyOf(inheritedSelections), null,
                request.getEnableThinking() == null || request.getEnableThinking(),
                request.getEnableWebSearch() == null || request.getEnableWebSearch(),
                request.getModelRef(),
                null, null, null));
    }

    @Override
    public SseEmitter subscribeEvents(Long userId, Long turnId, String lastEventIdHeader, String afterQuery) {
        ChatTurnPO turnPO = persistenceManager.findOwnedTurnById(userId, turnId);
        int afterSeq = parseCursor(lastEventIdHeader, afterQuery);
        boolean terminal = TurnStatusEnum.isTerminalStatus(turnPO.getStatus()) && !activeRegistry.isActive(turnId);
        return turnEventService.subscribe(turnId, afterSeq, terminal);
    }

    @Override
    public StopTurnVO stopTurn(Long userId, Long turnId) {
        ChatTurnPO turnPO = persistenceManager.findOwnedTurnById(userId, turnId);
        if (TurnStatusEnum.isTerminalStatus(turnPO.getStatus())) {
            return new StopTurnVO(turnId, turnPO.getStatus());
        }

        ActiveTurnRegistry.ActiveTurnState state = activeRegistry.find(turnId);
        if (state != null) {
            state.requestStop();
        }
        persistenceManager.updateTurnStopped(turnId);

        if (state == null) {
            activeRegistry.remove(turnPO.getConversationId(), turnId);
            finalizeOrphanedTurn(turnPO);
        }
        return new StopTurnVO(turnId, TurnStatusEnum.STOPPED.getCode());
    }

    @Override
    public boolean stopActiveTurnByConversation(Long userId, Long conversationId) {
        if (userId == null || conversationId == null || conversationId <= 0L) {
            return false;
        }
        Long activeTurnId = activeRegistry.findActiveTurnId(conversationId);
        if (activeTurnId == null) {
            ChatTurnPO running = persistenceManager.findActiveTurnByConversation(conversationId);
            if (running == null || running.getId() == null) {
                return false;
            }
            activeTurnId = running.getId();
        }
        StopTurnVO stopped = stopTurn(userId, activeTurnId);
        return stopped != null && TurnStatusEnum.STOPPED.getCode().equalsIgnoreCase(stopped.getStatus());
    }

    public static int parseCursor(String lastEventIdHeader, String afterQuery) {
        int headerVal = parseOptionalNonNegativeInt(lastEventIdHeader, HttpHeaderConstant.LAST_EVENT_ID);
        int queryVal = parseOptionalNonNegativeInt(afterQuery, PARAM_AFTER);
        return Math.max(headerVal, queryVal);
    }

    static TurnCompletionResult extractCompletionResult(
            Long conversationId,
            Long turnId,
            AgentModeEnum mode,
            TurnStatusEnum finalStatus,
            String errorCode,
            List<Map<String, Object>> blocks) {
        return TurnCompletionResult.fromBlocks(conversationId, turnId, mode, finalStatus, errorCode, blocks);
    }

    private SubmitTurnVO launchTurn(TurnLaunchSpec spec) {
        ConversationDTO convDTO = spec.conversation();
        ModelFactory.ResolvedModel resolvedModel = resolveTurnModel(spec);
        String modelId = resolvedModel != null ? resolvedModel.getModelName() : null;
        boolean platformManaged = resolvedModel == null || resolvedModel.isPlatformManaged();

        int beforeContextSize = agentStateManager.getContextSize(
                convDTO.resolveAgentUserKey(), convDTO.getSessionId());
        Long siteId = resolveOrCreateSiteId(spec.mode(), spec.userId(), convDTO);

        // 极短纯 DB 事务：建轮次 + 平台模型预冻结配额 + 落用户消息，配额不足时整体回滚零孤儿
        PreparedTurnLaunch prepared = executeInShortTransaction(() -> {
            ChatTurnPO createdTurn = persistenceManager.insertRunningTurn(
                    convDTO.getId(), spec.userId(), spec.mode(), modelId, beforeContextSize);
            QuotaFreezeResultDTO freezeRes = null;
            if (platformManaged && userQuotaService != null) {
                freezeRes = userQuotaService.freeze(QuotaOperationDTO.builder()
                        .userId(spec.userId())
                        .resourceCode(QuotaResourceEnum.LLM_TOKEN.getCode())
                        .bizNo(buildFreezeBizNo(createdTurn.getId()))
                        .amount(properties.getQuota().getDefaultFreezeTokens())
                        .minRequiredAmount(properties.getQuota().getMinRequiredTokens())
                        .remark("对话轮次预冻结（turn#" + createdTurn.getId() + "）")
                        .build());
            }
            persistUserMessage(spec, createdTurn.getId());
            return new PreparedTurnLaunch(createdTurn, freezeRes);
        });

        ChatTurnPO turnPO = prepared.turnPO();
        QuotaFreezeResultDTO freezeResult = prepared.freezeResult();

        int startSeq = turnEventService.publish(
                turnPO.getId(),
                SseEventTypeEnum.TURN_START,
                new SseFramePayloads.TurnStart(turnPO.getId(), convDTO.getId(), spec.mode().getCode()));
        turnPO.setLastSeq(startSeq);

        ActiveTurnRegistry.ActiveTurnState state = activeRegistry.register(convDTO.getId(), turnPO.getId());
        try {
            turnExecutor.submit(() -> runTurnAsync(spec, turnPO, siteId, resolvedModel, freezeResult, state));
        } catch (RejectedExecutionException ree) {
            activeRegistry.remove(convDTO.getId(), turnPO.getId());
            releaseQuotaSafely(spec.userId(), turnPO.getId(), platformManaged, freezeResult, "线程池拒绝提交释放预冻结");
            persistenceManager.finalizeTurnRecord(TurnFinalizeParam.builder()
                    .turnId(turnPO.getId())
                    .finalStatus(TurnStatusEnum.ERROR)
                    .modelId(modelId)
                    .errorCode("EXECUTOR_REJECTED")
                    .build());
            throw BusinessException.of(ErrorCodeEnum.TOO_MANY_REQUESTS, "系统繁忙，请稍后再试");
        }
        return new SubmitTurnVO(turnPO.getId(), TurnStatusEnum.RUNNING.getCode());
    }

    private void runTurnAsync(
            TurnLaunchSpec spec,
            ChatTurnPO turnPO,
            Long siteId,
            ModelFactory.ResolvedModel resolvedModel,
            QuotaFreezeResultDTO freezeResult,
            ActiveTurnRegistry.ActiveTurnState state) {

        long startMs = System.currentTimeMillis();
        int defaultContextWindow = resolvedModel != null && resolvedModel.getContextWindow() > 0
                ? resolvedModel.getContextWindow()
                : ModelFactory.DEFAULT_CONTEXT_WINDOW;
        AgentEventMapper mapper = new AgentEventMapper(
                turnPO.getId(),
                turnEventService,
                (source, callId, toolName, args, status, outputChars, offloaded, exitCode, costMs, errorMsg) ->
                        persistenceManager.saveToolCallLog(
                                turnPO, source, callId, toolName, args, status,
                                outputChars, offloaded, exitCode, costMs, errorMsg),
                defaultContextWindow,
                startMs,
                null);

        boolean platformManaged = resolvedModel == null || resolvedModel.isPlatformManaged();
        if (platformManaged && freezeResult != null && !freezeResult.isBypassed()) {
            long maxAllowedInTurn = freezeResult.getActualFrozen()
                    + Math.max(0L, freezeResult.getAvailableAfter())
                    + Math.max(0L, properties.getQuota().getStepOverdraftBufferTokens());
            double discount = properties.getQuota().getCacheReadDiscount();
            AtomicBoolean overdraftTriggered = new AtomicBoolean(false);
            mapper.setStepGuard(() -> {
                long billedSoFar = QuotaBillingUtils.calculateBilledTokens(
                        mapper.getTelemetry().totalPromptTokens(),
                        mapper.getTelemetry().cachedTokens(),
                        mapper.getTelemetry().totalCompletionTokens(),
                        discount);
                if (billedSoFar > maxAllowedInTurn && overdraftTriggered.compareAndSet(false, true)) {
                    log.warn("轮次步级配额止损触发，turnId={}, userId={}, billedSoFar={}, maxAllowed={}",
                            turnPO.getId(), turnPO.getUserId(), billedSoFar, maxAllowedInTurn);
                    mapper.emitStatus(EventSourceEnum.MAIN, QUOTA_OVERDRAFT_STOP_MSG);
                    state.requestStop();
                }
            });
        }

        TurnStatusEnum finalStatus = TurnStatusEnum.DONE;
        FinishReasonEnum finishReason = FinishReasonEnum.STOP;
        String errorCode = null;
        ConversationDTO convDTO = spec.conversation();

        try {
            TurnExecutionContext execCtx = TurnExecutionContext.builder()
                    .userId(turnPO.getUserId())
                    .conversationId(convDTO.getId())
                    .turnId(turnPO.getId())
                    .sessionId(convDTO.getSessionId())
                    .mode(spec.mode())
                    .siteId(siteId)
                    .userContent(spec.content())
                    .attachmentIds(spec.attachmentIds())
                    .selections(spec.selections())
                    .enableThinking(spec.enableThinking())
                    .enableWebSearch(spec.enableWebSearch())
                    .eventMapper(mapper)
                    .stopRequested(state.stopRequested)
                    .agentUserKey(convDTO.resolveAgentUserKey())
                    .sourceChannel(convDTO.resolveSourceChannel())
                    .sourceScope(convDTO.resolveSourceScope())
                    .disableLongTermMemory(convDTO.isGroupScope())
                    .promptPrefix(spec.promptPrefix())
                    .channelWindow(spec.channelWindow())
                    .resolvedModel(resolvedModel)
                    .build();
            spec.handler().execute(execCtx, state::bindHandle);
            if (state.stopRequested.get()) {
                finalStatus = TurnStatusEnum.STOPPED;
                finishReason = FinishReasonEnum.INTERRUPTED;
            }
        } catch (Exception e) {
            if (state.stopRequested.get()) {
                finalStatus = TurnStatusEnum.STOPPED;
                finishReason = FinishReasonEnum.INTERRUPTED;
            } else {
                log.error("轮次执行异常，turnId={}, mode={}, error={}",
                        turnPO.getId(), spec.mode().getCode(), e.getMessage(), e);
                finalStatus = TurnStatusEnum.ERROR;
                finishReason = FinishReasonEnum.ERROR;
                errorCode = e.getClass().getSimpleName();
                mapper.emitStatus(EventSourceEnum.MAIN,
                        "执行出错：" + (e.getMessage() != null ? e.getMessage() : "Execution failed"));
            }
        } finally {
            finalizeTurn(spec, turnPO, mapper, startMs, finalStatus, finishReason, errorCode,
                    platformManaged, freezeResult, state);
        }
    }

    private void finalizeTurn(
            TurnLaunchSpec spec,
            ChatTurnPO turnPO,
            AgentEventMapper mapper,
            long startMs,
            TurnStatusEnum finalStatus,
            FinishReasonEnum finishReason,
            String errorCode,
            boolean platformManaged,
            QuotaFreezeResultDTO freezeResult,
            ActiveTurnRegistry.ActiveTurnState state) {

        if (!state.finalized.compareAndSet(false, true)) {
            return;
        }
        ConversationDTO convDTO = spec.conversation();
        List<Map<String, Object>> blocks = Collections.emptyList();
        TurnStatusEnum callbackStatus = finalStatus;
        String callbackErrorCode = errorCode;

        try {
            long endMs = System.currentTimeMillis();
            mapper.getTelemetry().close(endMs);
            long elapsedMs = Math.max(1L, endMs - startMs);
            Map<String, Object> usageFrame = mapper.getTelemetry().toUsageFrameData(elapsedMs);
            turnEventService.publish(turnPO.getId(), SseEventTypeEnum.USAGE, usageFrame);

            blocks = mapper.snapshotBlocks();
            Long assistantMsgId = persistenceManager.insertAssistantMessage(
                    convDTO.getId(), turnPO.getId(), blocks, mapper.getTextPreview(), finishReason);

            String effectiveModelId = mapper.getTelemetry().latestModelName();
            if (effectiveModelId == null || effectiveModelId.isBlank()) {
                effectiveModelId = turnPO.getModelId();
            }
            int afterContextSize = agentStateManager.getContextSize(
                    convDTO.resolveAgentUserKey(), convDTO.getSessionId());
            persistenceManager.finalizeTurnRecord(TurnFinalizeParam.builder()
                    .turnId(turnPO.getId())
                    .finalStatus(finalStatus)
                    .modelId(effectiveModelId)
                    .promptTokens(mapper.getTelemetry().totalPromptTokens())
                    .completionTokens(mapper.getTelemetry().totalCompletionTokens())
                    .cachedTokens(mapper.getTelemetry().cachedTokens())
                    .cacheCreationTokens(mapper.getTelemetry().cacheCreationTokens())
                    .reasoningTokens(mapper.getTelemetry().reasoningTokens())
                    .stepCount(mapper.getTelemetry().stepCount())
                    .elapsedMs(elapsedMs)
                    .errorCode(errorCode)
                    .afterContextSize(afterContextSize)
                    .telemetry(mapper.getTelemetry().toTelemetryDto())
                    .build());

            int lastSeq = publishTurnEndFrame(turnPO.getId(), assistantMsgId, finishReason);
            persistenceManager.updateLastSeq(turnPO.getId(), lastSeq);
        } catch (Exception e) {
            log.error("轮次终态落库失败，turnId={}, error={}", turnPO.getId(), e.getMessage(), e);
            callbackStatus = TurnStatusEnum.ERROR;
            callbackErrorCode = e.getClass().getSimpleName();
        } finally {
            settleOrReleaseTurnQuota(turnPO, mapper, platformManaged, freezeResult);
            activeRegistry.remove(convDTO.getId(), turnPO.getId());
            turnEventService.completeTurn(turnPO.getId());
        }

        if (spec.completionCallback() != null) {
            try {
                TurnCompletionResult result = TurnCompletionResult.fromBlocks(
                        convDTO.getId(), turnPO.getId(), spec.mode(), callbackStatus, callbackErrorCode, blocks);
                spec.completionCallback().onComplete(result);
            } catch (Throwable t) {
                log.warn("执行内部轮次完成回调异常（已吞掉不影响终态），turnId={}, error={}",
                        turnPO.getId(), t.getMessage(), t);
            }
        }
    }

    private ModelFactory.ResolvedModel resolveTurnModel(TurnLaunchSpec spec) {
        ModelSlotEnum primarySlot = spec.handler().primaryModelSlot();
        if (userModelProviderService == null) {
            return modelFactory.resolveOptional(primarySlot).orElse(null);
        }
        String userDefaultRef = null;
        if (userAccountManager != null && spec.userId() != null) {
            UserPO user = userAccountManager.findUserById(spec.userId());
            userDefaultRef = user != null ? user.getDefaultModelRef() : null;
        }
        return userModelProviderService
                .resolveForTurn(spec.userId(), primarySlot, spec.requestedModelRef(), userDefaultRef)
                .orElse(null);
    }

    private <T> T executeInShortTransaction(java.util.function.Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }

    private void settleOrReleaseTurnQuota(
            ChatTurnPO turnPO,
            AgentEventMapper mapper,
            boolean platformManaged,
            QuotaFreezeResultDTO freezeResult) {
        if (!platformManaged || userQuotaService == null || freezeResult == null || freezeResult.isBypassed()) {
            return;
        }
        long billedTokens = QuotaBillingUtils.calculateBilledTokens(
                mapper.getTelemetry().totalPromptTokens(),
                mapper.getTelemetry().cachedTokens(),
                mapper.getTelemetry().totalCompletionTokens(),
                properties.getQuota().getCacheReadDiscount());
        try {
            if (billedTokens > 0L) {
                userQuotaService.settle(QuotaOperationDTO.builder()
                        .userId(turnPO.getUserId())
                        .resourceCode(QuotaResourceEnum.LLM_TOKEN.getCode())
                        .bizNo(buildSettleBizNo(turnPO.getId()))
                        .freezeBizNo(buildFreezeBizNo(turnPO.getId()))
                        .amount(billedTokens)
                        .remark("对话轮次结算（turn#" + turnPO.getId() + "）")
                        .build());
            } else {
                userQuotaService.release(QuotaOperationDTO.builder()
                        .userId(turnPO.getUserId())
                        .resourceCode(QuotaResourceEnum.LLM_TOKEN.getCode())
                        .bizNo(buildReleaseBizNo(turnPO.getId()))
                        .freezeBizNo(buildFreezeBizNo(turnPO.getId()))
                        .remark("对话轮次零消耗释放预冻结（turn#" + turnPO.getId() + "）")
                        .build());
            }
        } catch (Exception e) {
            log.error("轮次配额终态结算/释放失败，turnId={}, userId={}, billedTokens={}, error={}",
                    turnPO.getId(), turnPO.getUserId(), billedTokens, e.getMessage(), e);
        }
    }

    private void releaseQuotaSafely(
            Long userId, Long turnId, boolean platformManaged, QuotaFreezeResultDTO freezeResult, String remark) {
        if (!platformManaged || userQuotaService == null || freezeResult == null || freezeResult.isBypassed()) {
            return;
        }
        try {
            userQuotaService.release(QuotaOperationDTO.builder()
                    .userId(userId)
                    .resourceCode(QuotaResourceEnum.LLM_TOKEN.getCode())
                    .bizNo(buildReleaseBizNo(turnId))
                    .freezeBizNo(buildFreezeBizNo(turnId))
                    .remark(remark)
                    .build());
        } catch (Exception e) {
            log.warn("释放轮次预冻结失败，turnId={}, error={}", turnId, e.getMessage());
        }
    }

    private static String buildFreezeBizNo(Long turnId) {
        return "FREEZE:TURN:" + turnId;
    }

    private static String buildSettleBizNo(Long turnId) {
        return "SETTLE:TURN:" + turnId;
    }

    private static String buildReleaseBizNo(Long turnId) {
        return "RELEASE:TURN:" + turnId;
    }

    private void persistUserMessage(TurnLaunchSpec spec, Long turnId) {
        Map<String, Object> attachmentBlock = !spec.attachmentIds().isEmpty()
                ? persistenceManager.buildAttachmentBlock(spec.attachmentIds())
                : null;
        Map<String, Object> selectionBlock = (visualSelectionService != null && !spec.selections().isEmpty())
                ? visualSelectionService.toMessageBlock(spec.selections())
                : null;

        List<Map<String, Object>> prefixBlocks = new ArrayList<>(3);
        if (spec.senderBlock() != null && !spec.senderBlock().isEmpty()) {
            prefixBlocks.add(spec.senderBlock());
        }
        if (attachmentBlock != null && !attachmentBlock.isEmpty()) {
            prefixBlocks.add(attachmentBlock);
        }
        if (selectionBlock != null && !selectionBlock.isEmpty()) {
            prefixBlocks.add(selectionBlock);
        }

        if (prefixBlocks.isEmpty()) {
            persistenceManager.insertUserMessage(spec.conversation(), turnId, spec.content());
        } else if (prefixBlocks.size() == 1 && selectionBlock != null && !selectionBlock.isEmpty()) {
            persistenceManager.insertUserMessage(spec.conversation(), turnId, spec.content(), selectionBlock);
        } else {
            persistenceManager.insertUserMessage(spec.conversation(), turnId, spec.content(), prefixBlocks);
        }
    }

    private void rewindConversationBeforeMessage(
            ConversationDTO convDTO,
            AgentModeHandler handler,
            ChatMessagePO lastUserMsg) {
        Integer beforeContextSize = null;
        if (lastUserMsg.getTurnId() != null) {
            ChatTurnPO prevTurn = persistenceManager.findTurnById(lastUserMsg.getTurnId());
            if (prevTurn != null) {
                beforeContextSize = prevTurn.getBeforeContextSize();
            }
            persistenceManager.markTurnsRewoundFrom(convDTO.getId(), lastUserMsg.getTurnId());
        }
        List<ChatMessagePO> remainingMessages =
                persistenceManager.listMessagesBefore(convDTO.getId(), lastUserMsg.getId());
        String agentUserKey = convDTO.resolveAgentUserKey();
        agentStateManager.rewindStateBeforeLastTurn(
                agentUserKey, convDTO.getSessionId(), beforeContextSize, remainingMessages);
        harnessAgentExecutor.evictStateCache(handler.mode(), agentUserKey, convDTO.getSessionId());
        persistenceManager.rewindMessagesFrom(convDTO, lastUserMsg.getId());
    }

    private void finalizeOrphanedTurn(ChatTurnPO turnPO) {
        if (userQuotaService != null && turnPO != null && turnPO.getId() != null && turnPO.getUserId() != null) {
            try {
                userQuotaService.release(QuotaOperationDTO.builder()
                        .userId(turnPO.getUserId())
                        .resourceCode(QuotaResourceEnum.LLM_TOKEN.getCode())
                        .bizNo(buildReleaseBizNo(turnPO.getId()))
                        .freezeBizNo(buildFreezeBizNo(turnPO.getId()))
                        .remark("孤儿轮次手动中断释放预冻结")
                        .build());
            } catch (Exception e) {
                log.warn("孤儿轮次释放预冻结失败，turnId={}, error={}", turnPO.getId(), e.getMessage());
            }
        }
        Long msgId = persistenceManager.insertAssistantMessage(
                turnPO.getConversationId(), turnPO.getId(), Collections.emptyList(), "", FinishReasonEnum.INTERRUPTED);
        int lastSeq = publishTurnEndFrame(turnPO.getId(), msgId, FinishReasonEnum.INTERRUPTED);
        persistenceManager.updateLastSeq(turnPO.getId(), lastSeq);
        turnEventService.completeTurn(turnPO.getId());
    }

    private int publishTurnEndFrame(Long turnId, Long messageId, FinishReasonEnum finishReason) {
        return turnEventService.publish(
                turnId,
                SseEventTypeEnum.TURN_END,
                new SseFramePayloads.TurnEnd(messageId, finishReason.getCode()));
    }

    private Long resolveOrCreateSiteId(AgentModeEnum mode, Long userId, ConversationDTO convDTO) {
        if (mode != AgentModeEnum.TASK) {
            return null;
        }
        SiteDTO siteDTO = siteService.findByConversationId(convDTO.getId());
        return siteDTO != null ? siteDTO.getId() : null;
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

    private static int parseOptionalNonNegativeInt(String raw, String paramName) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            if (val < 0) {
                throw BusinessException.badRequest("参数 " + paramName + " 必须为非负整数");
            }
            return val;
        } catch (NumberFormatException e) {
            throw BusinessException.badRequest("参数 " + paramName + " 格式无效");
        }
    }
}
