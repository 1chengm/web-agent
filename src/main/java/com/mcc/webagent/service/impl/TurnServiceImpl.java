package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.event.SseFramePayloads;
import com.mcc.webagent.agent.event.TurnCompletionCallback;
import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.agent.mode.AgentModeHandler;
import com.mcc.webagent.agent.mode.AgentModeRegistry;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.FinishReasonEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.dto.VisualSelectionDTO;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.param.InternalSubmitTurnParam;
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
import com.mcc.webagent.service.VisualSelectionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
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
@Slf4j
public class TurnServiceImpl implements TurnService {

    private static final String PARAM_AFTER = "after";

    private final WebAgentProperties properties;

    private final ConversationService conversationService;

    private final SiteService siteService;

    private final AgentModeRegistry modeRegistry;

    private final ModelFactory modelFactory;

    private final TurnEventService turnEventService;

    private final TurnPersistenceManager persistenceManager;

    private final AgentStateManager agentStateManager;

    private final VisualSelectionService visualSelectionService;

    @Qualifier("turnExecutor")
    private final ExecutorService turnExecutor;

    private final Map<Long, ActiveTurnState> activeTurns = new ConcurrentHashMap<>(32);
    private final Map<Long, Long> activeTurnByConversation = new ConcurrentHashMap<>(32);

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

        ConversationDTO convDTO = conversationService.findOwnedConversation(userId, request.getConversationId());
        AgentModeEnum mode = resolveMode(convDTO);
        AgentModeHandler handler = modeRegistry.requireHandler(mode);
        List<Long> boundAttachments = persistenceManager.validateAndBindUploadAttachments(
                userId, convDTO.getId(), request.getAttachmentIds());
        List<VisualSelectionDTO> sanitizedSelections = visualSelectionService != null
                ? visualSelectionService.sanitize(request.getSelections())
                : Collections.emptyList();
        boolean enableThinking = request.getEnableThinking() == null || request.getEnableThinking();
        boolean enableWebSearch = request.getEnableWebSearch() == null || request.getEnableWebSearch();
        return launchTurn(
                userId, convDTO, mode, handler, request.getContent(),
                boundAttachments, sanitizedSelections, null, enableThinking, enableWebSearch, null, null, null);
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
        boolean enableThinking = param.getEnableThinking() == null || param.getEnableThinking();
        boolean enableWebSearch = param.getEnableWebSearch() == null || param.getEnableWebSearch();
        return launchTurn(
                param.getUserId(),
                convDTO,
                mode,
                handler,
                param.getContent(),
                Collections.emptyList(),
                Collections.emptyList(),
                senderBlock,
                enableThinking,
                enableWebSearch,
                param.getPromptPrefix(),
                param.getCompletionCallback(),
                param.getChannelWindow());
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

        String agentUserKey = convDTO.resolveAgentUserKey();
        agentStateManager.rewindStateBeforeLastTurn(
                agentUserKey,
                convDTO.getSessionId(),
                beforeContextSize,
                remainingMessages);
        handler.evictStateCache(agentUserKey, convDTO.getSessionId());
        persistenceManager.rewindMessagesFrom(convDTO, lastUserMsg.getId());

        boolean enableThinking = request.getEnableThinking() == null || request.getEnableThinking();
        boolean enableWebSearch = request.getEnableWebSearch() == null || request.getEnableWebSearch();
        return launchTurn(
                userId, convDTO, mode, handler, request.getContent(),
                inheritedAttachmentIds, inheritedSelections, null, enableThinking, enableWebSearch, null, null, null);
    }

    @Override
    public SseEmitter subscribeEvents(Long userId, Long turnId, String lastEventIdHeader, String afterQuery) {
        ChatTurnPO turnPO = persistenceManager.findOwnedTurnById(userId, turnId);
        int afterSeq = parseCursor(lastEventIdHeader, afterQuery);
        boolean terminal = TurnStatusEnum.isTerminalStatus(turnPO.getStatus()) && !activeTurns.containsKey(turnId);
        return turnEventService.subscribe(turnId, afterSeq, terminal);
    }

    @Override
    public StopTurnVO stopTurn(Long userId, Long turnId) {
        ChatTurnPO turnPO = persistenceManager.findOwnedTurnById(userId, turnId);
        if (TurnStatusEnum.isTerminalStatus(turnPO.getStatus())) {
            return new StopTurnVO(turnId, turnPO.getStatus());
        }

        ActiveTurnState state = activeTurns.get(turnId);
        if (state != null) {
            state.requestStop();
        }

        persistenceManager.updateTurnStopped(turnId);

        if (state == null) {
            activeTurnByConversation.remove(turnPO.getConversationId(), turnId);
            finalizeOrphanedTurn(turnPO);
        }
        return new StopTurnVO(turnId, TurnStatusEnum.STOPPED.getCode());
    }

    @Override
    public boolean stopActiveTurnByConversation(Long userId, Long conversationId) {
        if (userId == null || conversationId == null || conversationId <= 0L) {
            return false;
        }
        Long activeTurnId = activeTurnByConversation.get(conversationId);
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

    private SubmitTurnVO launchTurn(
            Long userId,
            ConversationDTO convDTO,
            AgentModeEnum mode,
            AgentModeHandler handler,
            String content,
            List<Long> attachmentIds,
            List<VisualSelectionDTO> selections,
            Map<String, Object> senderBlock,
            boolean enableThinking,
            boolean enableWebSearch,
            String promptPrefix,
            TurnCompletionCallback completionCallback,
            ChannelTaskWindowParam channelWindow) {

        ModelSlotEnum preferredSlot = handler.primaryModelSlot() != null ? handler.primaryModelSlot() : ModelSlotEnum.CHAT;
        ModelSlotEnum effectiveSlot = modelFactory.hasSlot(preferredSlot) ? preferredSlot : ModelSlotEnum.CHAT;
        String modelId = modelFactory.hasSlot(effectiveSlot) ? modelFactory.getModelName(effectiveSlot) : null;
        int beforeContextSize = agentStateManager.getContextSize(
                convDTO.resolveAgentUserKey(), convDTO.getSessionId());
        ChatTurnPO turnPO = persistenceManager.insertRunningTurn(
                convDTO.getId(), userId, mode, modelId, beforeContextSize);

        Long siteId = resolveOrCreateSiteId(mode, userId, convDTO);
        Map<String, Object> attachmentBlock = (attachmentIds != null && !attachmentIds.isEmpty())
                ? persistenceManager.buildAttachmentBlock(attachmentIds)
                : null;
        if (attachmentBlock != null && attachmentBlock.isEmpty()) {
            attachmentBlock = null;
        }
        Map<String, Object> selectionBlock = (visualSelectionService != null && selections != null && !selections.isEmpty())
                ? visualSelectionService.toMessageBlock(selections)
                : null;

        List<Map<String, Object>> prefixBlocks = new ArrayList<>(3);
        if (senderBlock != null && !senderBlock.isEmpty()) {
            prefixBlocks.add(senderBlock);
        }
        if (attachmentBlock != null) {
            prefixBlocks.add(attachmentBlock);
        }
        if (selectionBlock != null && !selectionBlock.isEmpty()) {
            prefixBlocks.add(selectionBlock);
        }
        if (prefixBlocks.isEmpty()) {
            persistenceManager.insertUserMessage(convDTO, turnPO.getId(), content);
        } else if (senderBlock == null && attachmentBlock == null && selectionBlock != null && !selectionBlock.isEmpty()) {
            persistenceManager.insertUserMessage(convDTO, turnPO.getId(), content, selectionBlock);
        } else {
            persistenceManager.insertUserMessage(convDTO, turnPO.getId(), content, prefixBlocks);
        }

        int startSeq = publishTurnStartFrame(turnPO.getId(), convDTO.getId(), mode);
        turnPO.setLastSeq(startSeq);

        ActiveTurnState state = new ActiveTurnState();
        activeTurns.put(turnPO.getId(), state);
        activeTurnByConversation.put(convDTO.getId(), turnPO.getId());
        List<Long> safeAttachments = attachmentIds != null ? List.copyOf(attachmentIds) : Collections.emptyList();
        List<VisualSelectionDTO> safeSelections = selections != null ? List.copyOf(selections) : Collections.emptyList();
        turnExecutor.submit(() -> runTurnAsync(
                convDTO, turnPO, mode, handler, siteId, content, safeAttachments, safeSelections,
                enableThinking, enableWebSearch, promptPrefix, completionCallback, channelWindow, state));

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
        return turnEventService.publish(
                turnId,
                SseEventTypeEnum.TURN_START,
                new SseFramePayloads.TurnStart(turnId, conversationId, mode.getCode()).toMap());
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
            String promptPrefix,
            TurnCompletionCallback completionCallback,
            ChannelTaskWindowParam channelWindow,
            ActiveTurnState state) {

        long startMs = System.currentTimeMillis();
        AgentEventMapper mapper = new AgentEventMapper(
                turnPO.getId(),
                turnEventService,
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
                    mapper, state.stopRequested,
                    convDTO.resolveAgentUserKey(),
                    convDTO.resolveSourceChannel(),
                    convDTO.resolveSourceScope(),
                    convDTO.isGroupScope(),
                    promptPrefix,
                    channelWindow);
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
                log.error("轮次执行异常，turnId={}, mode={}, error={}",
                        turnPO.getId(), mode.getCode(), e.getMessage(), e);
                finalStatus = TurnStatusEnum.ERROR;
                finishReason = FinishReasonEnum.ERROR;
                errorCode = e.getClass().getSimpleName();
                mapper.emitStatus(EventSourceEnum.MAIN,
                        "执行出错：" + (e.getMessage() != null ? e.getMessage() : "Execution failed"));
            }
        } finally {
            finalizeTurn(convDTO, turnPO, mode, mapper, startMs, finalStatus, finishReason, errorCode,
                    completionCallback, state);
        }
    }

    private void finalizeTurn(
            ConversationDTO convDTO,
            ChatTurnPO turnPO,
            AgentModeEnum mode,
            AgentEventMapper mapper,
            long startMs,
            TurnStatusEnum finalStatus,
            FinishReasonEnum finishReason,
            String errorCode,
            TurnCompletionCallback completionCallback,
            ActiveTurnState state) {

        if (!state.finalized.compareAndSet(false, true)) {
            return;
        }
        List<Map<String, Object>> blocks = Collections.emptyList();
        TurnStatusEnum callbackStatus = finalStatus;
        String callbackErrorCode = errorCode;
        try {
            long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
            Map<String, Object> usageFrame = mapper.usageAccumulator().toUsageFrameData(elapsedMs);
            turnEventService.publish(turnPO.getId(), SseEventTypeEnum.USAGE, usageFrame);

            blocks = mapper.snapshotBlocks();
            Long assistantMsgId = persistenceManager.insertAssistantMessage(
                    convDTO.getId(), turnPO.getId(), blocks, mapper.textPreview(), finishReason);

            int afterContextSize = agentStateManager.getContextSize(
                    convDTO.resolveAgentUserKey(), convDTO.getSessionId());
            persistenceManager.finalizeTurnRecord(
                    turnPO.getId(),
                    finalStatus,
                    mapper.usageAccumulator().totalPromptTokens(),
                    mapper.usageAccumulator().totalCompletionTokens(),
                    mapper.usageAccumulator().detailMap(),
                    mapper.toolCallCount(),
                    elapsedMs,
                    errorCode,
                    afterContextSize);

            int lastSeq = publishTurnEndFrame(turnPO.getId(), assistantMsgId, finishReason);
            persistenceManager.updateLastSeq(turnPO.getId(), lastSeq);
        } catch (Exception e) {
            log.error("轮次终态落库失败，turnId={}, error={}", turnPO.getId(), e.getMessage(), e);
            callbackStatus = TurnStatusEnum.ERROR;
            callbackErrorCode = e.getClass().getSimpleName();
        } finally {
            activeTurns.remove(turnPO.getId());
            activeTurnByConversation.remove(convDTO.getId(), turnPO.getId());
            turnEventService.completeTurn(turnPO.getId());
        }

        if (completionCallback != null) {
            try {
                TurnCompletionResult result = extractCompletionResult(
                        convDTO.getId(), turnPO.getId(), mode, callbackStatus, callbackErrorCode, blocks);
                completionCallback.onComplete(result);
            } catch (Throwable t) {
                log.warn("执行内部轮次完成回调异常（已吞掉不影响终态），turnId={}, error={}",
                        turnPO.getId(), t.getMessage(), t);
            }
        }
    }

    /**
     * 仅扫描本轮 {@code blocks} 快照提取正文与本轮新产出的站点/PPT 产物标识，确保后续纯文字追问不重复触发产物回推。
     */
    static TurnCompletionResult extractCompletionResult(
            Long conversationId,
            Long turnId,
            AgentModeEnum mode,
            TurnStatusEnum finalStatus,
            String errorCode,
            List<Map<String, Object>> blocks) {

        StringBuilder mainText = new StringBuilder();
        StringBuilder fallbackText = new StringBuilder();
        Long builtSiteId = null;
        Integer builtSiteVersion = null;
        Long pptArtifactId = null;
        String pptStage = null;

        if (blocks != null) {
            for (Map<String, Object> block : blocks) {
                if (block == null) {
                    continue;
                }
                Object typeObj = block.get("type");
                if (MessageBlockTypeEnum.TEXT.matches(typeObj)) {
                    String text = block.get("text") != null ? String.valueOf(block.get("text")) : "";
                    if (!text.isEmpty()) {
                        String source = block.get("source") != null ? String.valueOf(block.get("source")) : null;
                        if (source == null || source.isBlank() || EventSourceEnum.MAIN.matches(source)) {
                            mainText.append(text);
                        }
                        fallbackText.append(text);
                    }
                    continue;
                }
                if (!MessageBlockTypeEnum.ARTIFACT.matches(typeObj)) {
                    continue;
                }
                String kind = block.get("kind") != null ? String.valueOf(block.get("kind")).trim() : "";
                String status = block.get("status") != null
                        ? String.valueOf(block.get("status")).trim().toLowerCase(Locale.ROOT)
                        : "";
                Map<?, ?> meta = block.get("meta") instanceof Map<?, ?> m ? m : null;

                if (ArtifactKindEnum.WEB_APP.getCode().equalsIgnoreCase(kind)
                        && ArtifactStatusEnum.READY.getStreamCode().equals(status)) {
                    Long siteId = parseLongOrNull(block.get("siteId"));
                    if (siteId == null && meta != null) {
                        siteId = parseLongOrNull(meta.get("siteId"));
                    }
                    Integer version = parseIntOrNull(block.get("version"));
                    if (version == null && meta != null) {
                        version = parseIntOrNull(meta.get("version"));
                    }
                    if (siteId != null) {
                        builtSiteId = siteId;
                    }
                    if (version != null) {
                        builtSiteVersion = version;
                    }
                } else if (ArtifactKindEnum.PPT.getCode().equalsIgnoreCase(kind)) {
                    String metaStage = meta != null && meta.get("stage") != null
                            ? String.valueOf(meta.get("stage")).trim().toLowerCase(Locale.ROOT)
                            : "";
                    Long artifactId = parseLongOrNull(block.get("artifactId"));
                    if ("ready".equals(metaStage) || ArtifactStatusEnum.READY.getStreamCode().equals(status)) {
                        pptStage = "ready";
                        pptArtifactId = artifactId;
                    } else if ("outline".equals(metaStage)) {
                        pptStage = "outline";
                        pptArtifactId = artifactId;
                    }
                }
            }
        }

        String assistantText = !mainText.isEmpty() ? mainText.toString().trim() : fallbackText.toString().trim();
        return new TurnCompletionResult(
                conversationId,
                turnId,
                mode,
                finalStatus,
                errorCode,
                assistantText,
                builtSiteId,
                builtSiteVersion,
                pptArtifactId,
                pptStage);
    }

    private static Long parseLongOrNull(Object raw) {
        if (raw instanceof Number n) {
            return n.longValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Integer parseIntOrNull(Object raw) {
        if (raw instanceof Number n) {
            return n.intValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private void finalizeOrphanedTurn(ChatTurnPO turnPO) {
        Long msgId = persistenceManager.insertAssistantMessage(
                turnPO.getConversationId(),
                turnPO.getId(),
                Collections.emptyList(),
                "",
                FinishReasonEnum.INTERRUPTED);
        int lastSeq = publishTurnEndFrame(turnPO.getId(), msgId, FinishReasonEnum.INTERRUPTED);
        persistenceManager.updateLastSeq(turnPO.getId(), lastSeq);
        turnEventService.completeTurn(turnPO.getId());
    }

    private int publishTurnEndFrame(Long turnId, Long messageId, FinishReasonEnum finishReason) {
        return turnEventService.publish(
                turnId,
                SseEventTypeEnum.TURN_END,
                new SseFramePayloads.TurnEnd(messageId, finishReason.getCode()).toMap());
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
