package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.common.util.SitePathUtils;
import com.mcc.webagent.common.util.TurnTelemetryAssembler;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.mapper.SiteMapper;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.ConversationPageParam;
import com.mcc.webagent.model.param.ArtifactQueryParam;
import com.mcc.webagent.model.param.CreateChannelConversationParam;
import com.mcc.webagent.model.param.MessageQueryParam;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.po.SitePO;
import com.mcc.webagent.model.request.CreateConversationRequest;
import com.mcc.webagent.model.request.ForkConversationRequest;
import com.mcc.webagent.model.request.PromoteConversationRequest;
import com.mcc.webagent.model.vo.ActiveTurnVO;
import com.mcc.webagent.model.vo.ConversationDetailVO;
import com.mcc.webagent.model.vo.ConversationListVO;
import com.mcc.webagent.model.vo.ConversationVO;
import com.mcc.webagent.model.vo.LatestArtifactVO;
import com.mcc.webagent.model.vo.MessageListVO;
import com.mcc.webagent.model.vo.MessageVO;
import com.mcc.webagent.model.vo.SessionTelemetryVO;
import com.mcc.webagent.model.vo.SiteVO;
import com.mcc.webagent.model.vo.WorkspaceFileArtifactVO;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.SiteService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * {@link ConversationService} 默认实现：通过 {@link BeanCopyUtils} 完成 PO 到 DTO/VO 转换，
 * 并基于 {@link AgentStateManager} 实现零 LLM 延迟的无损会话分叉（Fork）。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ConversationServiceImpl implements ConversationService {


    private final ChatConversationMapper conversationMapper;
    private final ChatMessageMapper messageMapper;
    private final ChatTurnMapper turnMapper;
    private final SiteMapper siteMapper;
    private final PptDeckManager pptDeckManager;
    private final SiteService siteService;
    private final WebAgentProperties properties;
    private final AgentStateManager agentStateManager;
    private final ObjectStorageManager storageManager;
    private final ArtifactManager artifactManager;

    @Override
    public ConversationVO createConversation(Long userId, CreateConversationRequest request) {
        AgentModeEnum mode = resolveCreateMode(request != null ? request.getMode() : null);
        String title = normalizeTitle(request != null ? request.getTitle() : null, ChatConstant.DEFAULT_CONVERSATION_TITLE);
        ChatConversationPO convPO = insertConversationRecord(
                userId, mode, null, null, 0, title,
                ChannelTypeEnum.WEB.getCode(), ChannelChatScopeEnum.DM.getCode(), null);
        // Task 会话不再强绑定 site，仅在模型显式调用 init_web_app 时懒创建
        return toConversationVO(convPO, null);
    }

    @Override
    public ConversationDTO createChannelConversation(CreateChannelConversationParam param) {
        if (param == null || param.getOwnerUserId() == null) {
            throw BusinessException.badRequest("渠道会话归属用户 ID 不能为空");
        }
        AgentModeEnum mode = param.getMode() != null ? param.getMode() : AgentModeEnum.CHAT;
        if (!mode.isMvpEnabled()) {
            throw BusinessException.notImplemented("该模式暂未开放：" + mode.getCode());
        }
        ChannelTypeEnum sourceChannel = param.getSourceChannel() != null ? param.getSourceChannel() : ChannelTypeEnum.WEB;
        ChannelChatScopeEnum sourceScope = param.getSourceScope() != null ? param.getSourceScope() : ChannelChatScopeEnum.DM;
        String title = normalizeTitle(param.getTitle(), ChatConstant.DEFAULT_CONVERSATION_TITLE);
        String agentUserKey = (param.getAgentUserKey() != null && !param.getAgentUserKey().isBlank())
                ? param.getAgentUserKey().trim()
                : null;

        ChatConversationPO convPO = insertConversationRecord(
                param.getOwnerUserId(),
                mode,
                null,
                null,
                0,
                title,
                sourceChannel.getCode(),
                sourceScope.getCode(),
                agentUserKey);
        return BeanCopyUtils.copy(convPO, ConversationDTO::new);
    }

    @Override
    public ConversationListVO listConversations(ConversationPageParam param) {
        Long userId = param.getUserId();
        Integer pageParam = param.getPage();
        Integer sizeParam = param.getSize();
        int page = (pageParam == null || pageParam < 1) ? 1 : pageParam;
        int size = (sizeParam == null || sizeParam < 1)
                ? ChatConstant.DEFAULT_PAGE_SIZE
                : Math.min(sizeParam, ChatConstant.MAX_PAGE_SIZE);
        long offset = (long) (page - 1) * size;

        Long totalObj = conversationMapper.selectCount(
                new LambdaQueryWrapper<ChatConversationPO>()
                        .eq(ChatConversationPO::getUserId, userId)
                        .eq(ChatConversationPO::getDeleted, Boolean.FALSE));
        long total = totalObj != null ? totalObj : 0L;

        if (total == 0L || offset >= total) {
            return new ConversationListVO(Collections.emptyList(), total);
        }

        List<ChatConversationPO> records = conversationMapper.selectList(
                new LambdaQueryWrapper<ChatConversationPO>()
                        .eq(ChatConversationPO::getUserId, userId)
                        .eq(ChatConversationPO::getDeleted, Boolean.FALSE)
                        .orderByDesc(ChatConversationPO::getLastMessageAt)
                        .orderByDesc(ChatConversationPO::getId)
                        .last("LIMIT " + size + " OFFSET " + offset));

        Map<Long, Long> convToSiteId = loadSiteIdMap(records);
        List<ConversationVO> items = new ArrayList<>(records.size());
        for (ChatConversationPO record : records) {
            items.add(toConversationVO(record, convToSiteId.get(record.getId())));
        }
        return new ConversationListVO(items, total);
    }

    @Override
    public ConversationDetailVO getConversationDetail(Long userId, Long conversationId) {
        ChatConversationPO convPO = findOwnedConversationPO(userId, conversationId);
        SiteDTO siteDTO = siteService.findByConversationId(conversationId);
        SiteVO siteVO = siteService.toSiteVO(siteDTO);
        LatestArtifactVO latestArtifact = loadLatestArtifact(convPO, siteDTO);
        ActiveTurnVO activeTurn = loadActiveTurn(conversationId);
        List<WorkspaceFileArtifactVO> workspaceFiles = artifactManager.listWorkspaceFilesByConversationId(conversationId);
        SessionTelemetryVO telemetry = loadSessionTelemetry(
                conversationId, activeTurn != null ? activeTurn.getTurnId() : null);
        ConversationVO convVO = toConversationVO(convPO, siteDTO != null ? siteDTO.getId() : null);
        return new ConversationDetailVO(convVO, latestArtifact, siteVO, activeTurn, workspaceFiles, telemetry);
    }

    @Override
    public MessageListVO getMessages(MessageQueryParam param) {
        findOwnedConversationPO(param.getUserId(), param.getConversationId());
        Integer limitParam = param.getLimit();
        int limit = (limitParam == null || limitParam <= 0)
                ? ChatConstant.DEFAULT_MESSAGE_LIMIT
                : Math.min(limitParam, ChatConstant.MAX_MESSAGE_LIMIT);

        LambdaQueryWrapper<ChatMessagePO> query = new LambdaQueryWrapper<ChatMessagePO>()
                .eq(ChatMessagePO::getConversationId, param.getConversationId());
        if (param.getBeforeId() != null && param.getBeforeId() > 0L) {
            query.lt(ChatMessagePO::getId, param.getBeforeId());
        }
        query.orderByDesc(ChatMessagePO::getId)
                .last("LIMIT " + (limit + 1));

        List<ChatMessagePO> rows = messageMapper.selectList(query);
        boolean hasMore = rows.size() > limit;
        List<ChatMessagePO> pageRows = hasMore
                ? new ArrayList<>(rows.subList(0, limit))
                : new ArrayList<>(rows);
        Collections.reverse(pageRows);

        Map<Long, ChatTurnPO> turnsById = loadAssistantTurnsById(pageRows);
        List<MessageVO> items = new ArrayList<>(pageRows.size());
        for (ChatMessagePO row : pageRows) {
            MessageVO vo = BeanCopyUtils.copy(row, MessageVO::new);
            if (vo.getBlocks() == null) {
                vo.setBlocks(Collections.emptyList());
            }
            if ("assistant".equalsIgnoreCase(row.getRole()) && row.getTurnId() != null) {
                vo.setUsage(TurnTelemetryAssembler.toMessageUsage(turnsById.get(row.getTurnId())));
            }
            items.add(vo);
        }
        return new MessageListVO(items, hasMore);
    }

    private SessionTelemetryVO loadSessionTelemetry(Long conversationId, Long excludeActiveTurnId) {
        if (turnMapper == null || conversationId == null) {
            return null;
        }
        List<ChatTurnPO> turns = turnMapper.selectList(
                new LambdaQueryWrapper<ChatTurnPO>()
                        .eq(ChatTurnPO::getConversationId, conversationId)
                        .orderByAsc(ChatTurnPO::getId));
        return TurnTelemetryAssembler.aggregateSession(turns, excludeActiveTurnId);
    }

    private Map<Long, ChatTurnPO> loadAssistantTurnsById(List<ChatMessagePO> pageRows) {
        if (turnMapper == null || pageRows == null || pageRows.isEmpty()) {
            return Collections.emptyMap();
        }
        Set<Long> turnIds = new LinkedHashSet<>();
        for (ChatMessagePO row : pageRows) {
            if (row != null && "assistant".equalsIgnoreCase(row.getRole()) && row.getTurnId() != null) {
                turnIds.add(row.getTurnId());
            }
        }
        if (turnIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<ChatTurnPO> turns = turnMapper.selectBatchIds(turnIds);
        if (turns == null || turns.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, ChatTurnPO> map = new HashMap<>(turns.size() * 2);
        for (ChatTurnPO turn : turns) {
            if (turn != null && turn.getId() != null) {
                map.put(turn.getId(), turn);
            }
        }
        return map;
    }

    @Override
    public ConversationVO forkConversation(Long userId, Long sourceConversationId, ForkConversationRequest request) {
        ChatConversationPO source = findOwnedConversationPO(userId, sourceConversationId);
        ensureNoActiveTurn(source.getId(), "当前会话有正在运行的任务，请等待完成后再创建分支");
        AgentModeEnum sourceMode = resolveModeOrDefault(source.getMode());
        if (sourceMode == AgentModeEnum.TASK) {
            throw BusinessException.badRequest("Task 工作模式暂不支持 Fork 分支，请新建 Task 会话或从普通对话升格派生");
        }
        Long anchorId = request != null ? request.getForkFromMessageId() : null;
        return cloneConversation(userId, source, sourceMode, anchorId, "（分支）", true);
    }

    @Override
    public ConversationVO promoteConversation(Long userId, Long sourceConversationId, PromoteConversationRequest request) {
        ChatConversationPO source = findOwnedConversationPO(userId, sourceConversationId);
        ensureNoActiveTurn(source.getId(), "当前会话有正在运行的任务，请等待完成后再升级派生");
        AgentModeEnum sourceMode = resolveModeOrDefault(source.getMode());
        String rawTargetMode = request != null ? request.getTargetMode() : null;
        Optional<AgentModeEnum> targetOpt = AgentModeEnum.fromCode(rawTargetMode);
        if (targetOpt.isEmpty() || !targetOpt.get().isMvpEnabled()) {
            throw BusinessException.badRequest("不支持的升级目标模式：" + rawTargetMode);
        }
        AgentModeEnum targetMode = targetOpt.get();
        if (!sourceMode.canPromoteTo(targetMode)) {
            throw BusinessException.badRequest("仅支持从普通对话升级派生为 Task 或 PPT 会话，Task 与 PPT 之间不可互转或回退");
        }
        String suffix = targetMode == AgentModeEnum.TASK ? "（Task）" : "（PPT）";
        Long anchorId = request != null ? request.getForkFromMessageId() : null;
        return cloneConversation(userId, source, targetMode, anchorId, suffix, false);
    }

    private ConversationVO cloneConversation(
            Long userId,
            ChatConversationPO source,
            AgentModeEnum targetMode,
            Long requestedAnchorId,
            String titleSuffix,
            boolean sameModeFork) {

        List<ChatMessagePO> allSourceMessages = messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessagePO>()
                        .eq(ChatMessagePO::getConversationId, source.getId())
                        .orderByAsc(ChatMessagePO::getId));

        List<ChatMessagePO> messagesToClone = sliceSourceMessages(allSourceMessages, requestedAnchorId);
        boolean truncated = messagesToClone.size() < allSourceMessages.size();
        Long actualForkFromMessageId = messagesToClone.isEmpty()
                ? null
                : messagesToClone.get(messagesToClone.size() - 1).getId();

        Integer sliceLimit = resolveForkSliceLimit(messagesToClone);

        String baseTitle = source.getTitle() != null && !source.getTitle().isBlank()
                ? source.getTitle()
                : ChatConstant.DEFAULT_CONVERSATION_TITLE;
        String forkedTitle = normalizeTitle(baseTitle + " " + titleSuffix, ChatConstant.DEFAULT_FORK_TITLE);

        ConversationDTO sourceDTO = BeanCopyUtils.copy(source, ConversationDTO::new);
        String sourceAgentUserKey = sourceDTO.resolveAgentUserKey();
        boolean preserveGroupScope = sourceDTO.isGroupScope();
        String forkedSourceChannel = preserveGroupScope
                ? sourceDTO.resolveSourceChannel().getCode()
                : ChannelTypeEnum.WEB.getCode();
        String forkedSourceScope = preserveGroupScope
                ? ChannelChatScopeEnum.GROUP.getCode()
                : ChannelChatScopeEnum.DM.getCode();
        String forkedAgentUserKey = preserveGroupScope ? sourceAgentUserKey : null;

        ChatConversationPO forked = insertConversationRecord(
                userId,
                targetMode,
                source.getId(),
                actualForkFromMessageId,
                messagesToClone.size(),
                forkedTitle,
                forkedSourceChannel,
                forkedSourceScope,
                forkedAgentUserKey);

        for (ChatMessagePO srcMsg : messagesToClone) {
            ChatMessagePO copy = new ChatMessagePO();
            copy.setConversationId(forked.getId());
            copy.setTurnId(null);
            copy.setRole(srcMsg.getRole());
            copy.setBlocks(deepCopyBlocks(srcMsg.getBlocks()));
            copy.setTextPreview(srcMsg.getTextPreview());
            copy.setFinishReason(srcMsg.getFinishReason());
            copy.setInherited(Boolean.TRUE);
            copy.setCreatedAt(srcMsg.getCreatedAt() != null ? srcMsg.getCreatedAt() : OffsetDateTime.now());
            messageMapper.insert(copy);
        }

        if (agentStateManager != null) {
            agentStateManager.cloneState(
                    sourceAgentUserKey,
                    source.getSessionId(),
                    forked.getSessionId(),
                    sliceLimit,
                    truncated,
                    messagesToClone);
        }

        if (sameModeFork && targetMode == AgentModeEnum.PPT) {
            clonePptDeckForFork(userId, source.getId(), forked.getId());
        }
        return toConversationVO(forked, null);
    }

    @Override
    public void deleteConversation(Long userId, Long conversationId) {
        findOwnedConversationPO(userId, conversationId);
        ensureNoActiveTurn(conversationId, "当前会话有正在运行的任务，请先停止后再删除");

        OffsetDateTime now = OffsetDateTime.now();
        int updated = conversationMapper.update(
                null,
                new LambdaUpdateWrapper<ChatConversationPO>()
                        .eq(ChatConversationPO::getId, conversationId)
                        .eq(ChatConversationPO::getUserId, userId)
                        .eq(ChatConversationPO::getDeleted, Boolean.FALSE)
                        .set(ChatConversationPO::getDeleted, Boolean.TRUE)
                        .set(ChatConversationPO::getUpdatedAt, now));
        if (updated == 0) {
            throw BusinessException.notFound("会话不存在：" + conversationId);
        }
        log.info("Soft-deleted conversation: conversationId={}, userId={}", conversationId, userId);
    }

    @Override
    public ConversationDTO findOwnedConversation(Long userId, Long conversationId) {
        return BeanCopyUtils.copy(findOwnedConversationPO(userId, conversationId), ConversationDTO::new);
    }

    private ChatConversationPO findOwnedConversationPO(Long userId, Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            throw BusinessException.badRequest("会话 ID 非法");
        }
        ChatConversationPO convPO = conversationMapper.selectById(conversationId);
        if (convPO == null || Boolean.TRUE.equals(convPO.getDeleted())) {
            throw BusinessException.notFound("会话不存在：" + conversationId);
        }
        if (!Objects.equals(userId, convPO.getUserId())) {
            throw BusinessException.forbidden("无权访问会话：" + conversationId);
        }
        return convPO;
    }

    private AgentModeEnum resolveCreateMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return AgentModeEnum.CHAT;
        }
        Optional<AgentModeEnum> parsed = AgentModeEnum.fromCode(rawMode);
        if (parsed.isEmpty()) {
            throw BusinessException.badRequest("无效的会话模式：" + rawMode);
        }
        AgentModeEnum mode = parsed.get();
        if (!mode.isMvpEnabled()) {
            throw BusinessException.notImplemented("该模式暂未在 MVP 阶段开放：" + mode.getCode());
        }
        return mode;
    }

    private void ensureNoActiveTurn(Long conversationId, String message) {
        if (turnMapper == null) {
            return;
        }
        Long activeTurnCount = turnMapper.selectCount(
                new LambdaQueryWrapper<ChatTurnPO>()
                        .eq(ChatTurnPO::getConversationId, conversationId)
                        .in(ChatTurnPO::getStatus, TurnStatusEnum.activeStatusCodes()));
        if (activeTurnCount != null && activeTurnCount > 0L) {
            throw BusinessException.conflict(ErrorCodeEnum.TURN_ACTIVE_CONFLICT, message);
        }
    }

    private AgentModeEnum resolveModeOrDefault(String rawMode) {
        return AgentModeEnum.fromCode(rawMode).orElse(AgentModeEnum.CHAT);
    }

    private static List<ChatMessagePO> sliceSourceMessages(
            List<ChatMessagePO> allMessages,
            Long requestedAnchorId) {
        if (allMessages == null || allMessages.isEmpty()) {
            if (requestedAnchorId != null) {
                throw BusinessException.badRequest("指定的分叉消息不存在或不属于源会话：" + requestedAnchorId);
            }
            return Collections.emptyList();
        }
        if (requestedAnchorId == null) {
            return allMessages;
        }
        int anchorIdx = -1;
        for (int i = 0; i < allMessages.size(); i++) {
            if (Objects.equals(allMessages.get(i).getId(), requestedAnchorId)) {
                anchorIdx = i;
                break;
            }
        }
        if (anchorIdx < 0) {
            throw BusinessException.badRequest("指定的分叉消息不存在或不属于源会话：" + requestedAnchorId);
        }
        return new ArrayList<>(allMessages.subList(0, anchorIdx + 1));
    }

    private Integer resolveForkSliceLimit(List<ChatMessagePO> clonedMessages) {
        if (clonedMessages == null || clonedMessages.isEmpty()) {
            return null;
        }
        ChatMessagePO lastCloned = clonedMessages.get(clonedMessages.size() - 1);
        if (lastCloned.getTurnId() == null) {
            return null;
        }
        ChatTurnPO turn = turnMapper.selectById(lastCloned.getTurnId());
        return turn != null ? turn.getAfterContextSize() : null;
    }

    private static List<Map<String, Object>> deepCopyBlocks(List<Map<String, Object>> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> copied = new ArrayList<>(blocks.size());
        for (Map<String, Object> block : blocks) {
            copied.add(block != null ? new LinkedHashMap<>(block) : Collections.emptyMap());
        }
        return copied;
    }

    private ChatConversationPO insertConversationRecord(
            Long userId,
            AgentModeEnum mode,
            Long parentConversationId,
            Long forkFromMessageId,
            int initialMessageCount,
            String title,
            String sourceChannel,
            String sourceScope,
            String agentUserKey) {

        OffsetDateTime now = OffsetDateTime.now();
        ChatConversationPO convPO = new ChatConversationPO();
        convPO.setUserId(userId);
        convPO.setAgentId(mode.getAgentId());
        convPO.setMode(mode.getCode());
        convPO.setParentConversationId(parentConversationId);
        convPO.setForkFromMessageId(forkFromMessageId);
        convPO.setTitle(title);
        convPO.setSessionId(ChatConstant.TEMP_SESSION_ID_PREFIX + UUID.randomUUID());
        convPO.setSourceChannel(sourceChannel != null ? sourceChannel : ChannelTypeEnum.WEB.getCode());
        convPO.setSourceScope(sourceScope != null ? sourceScope : ChannelChatScopeEnum.DM.getCode());
        convPO.setAgentUserKey(agentUserKey);
        convPO.setLastMessageAt(now);
        convPO.setMessageCount(initialMessageCount);
        convPO.setArchived(Boolean.FALSE);
        convPO.setDeleted(Boolean.FALSE);
        convPO.setCreatedAt(now);
        convPO.setUpdatedAt(now);

        conversationMapper.insert(convPO);
        convPO.setSessionId(ChatConstant.SESSION_ID_PREFIX + convPO.getId());
        conversationMapper.updateById(convPO);
        return convPO;
    }

    private void clonePptDeckForFork(Long userId, Long sourceConversationId, Long forkedConversationId) {
        PptDeckPO sourceDeck = pptDeckManager.findByConversationId(sourceConversationId);
        if (sourceDeck == null) {
            return;
        }

        OffsetDateTime now = OffsetDateTime.now();
        PptDeckPO copiedDeck = new PptDeckPO();
        copiedDeck.setUserId(userId);
        copiedDeck.setConversationId(forkedConversationId);
        copiedDeck.setArtifactId(null);
        copiedDeck.setTitle(sourceDeck.getTitle());
        copiedDeck.setThemeId(sourceDeck.getThemeId());
        copiedDeck.setStatus(sourceDeck.getStatus());
        copiedDeck.setStage(sourceDeck.getStage());
        copiedDeck.setErrorMsg(sourceDeck.getErrorMsg());
        copiedDeck.setOutlineJson(sourceDeck.getOutlineJson());
        copiedDeck.setSlidesJson(sourceDeck.getSlidesJson() != null ? new ArrayList<>(sourceDeck.getSlidesJson()) : Collections.emptyList());
        copiedDeck.setSourceSummary(sourceDeck.getSourceSummary() != null ? new ArrayList<>(sourceDeck.getSourceSummary()) : Collections.emptyList());
        copiedDeck.setRevision(1);
        copiedDeck.setCreatedAt(now);
        copiedDeck.setUpdatedAt(now);
        pptDeckManager.insertDeck(copiedDeck);

        if (sourceDeck.getArtifactId() == null) {
            return;
        }
        ArtifactPO srcArtifact = artifactManager.findById(sourceDeck.getArtifactId());
        if (srcArtifact == null) {
            return;
        }

        ArtifactPO newArtifact = new ArtifactPO();
        newArtifact.setUserId(userId);
        newArtifact.setConversationId(forkedConversationId);
        newArtifact.setTurnId(null);
        newArtifact.setSiteId(null);
        newArtifact.setKind(srcArtifact.getKind());
        newArtifact.setStatus(srcArtifact.getStatus());
        newArtifact.setTitle(srcArtifact.getTitle());
        newArtifact.setFilename(srcArtifact.getFilename());
        newArtifact.setContentType(srcArtifact.getContentType());
        newArtifact.setCreatedAt(now);

        Map<String, Object> newMeta = new LinkedHashMap<>(8);
        if (srcArtifact.getMeta() != null) {
            newMeta.putAll(srcArtifact.getMeta());
        }
        newMeta.put("deckId", copiedDeck.getId());
        newMeta.put("revision", 1);
        newArtifact.setMeta(newMeta);

        boolean hasReadyBinary = ArtifactStatusEnum.READY.getDbCode().equals(srcArtifact.getStatus())
                && srcArtifact.getObjectKey() != null
                && !srcArtifact.getObjectKey().isBlank();
        if (hasReadyBinary) {
            String bucket = (srcArtifact.getBucket() != null && !srcArtifact.getBucket().isBlank())
                    ? srcArtifact.getBucket()
                    : storageManager.defaultBucket();
            String dstKey = "ppt/" + userId + "/" + copiedDeck.getId() + "/v1.pptx";
            long sizeBytes = srcArtifact.getSizeBytes() != null ? srcArtifact.getSizeBytes() : -1L;
            String contentType = srcArtifact.getContentType() != null
                    ? srcArtifact.getContentType()
                    : "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            try (InputStream in = storageManager.getObject(bucket, srcArtifact.getObjectKey())) {
                storageManager.putObject(bucket, dstKey, in, sizeBytes, contentType);
            } catch (BusinessException e) {
                throw e;
            } catch (Exception e) {
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "复制 PPT 产物失败：" + e.getMessage(), e);
            }
            newArtifact.setBucket(bucket);
            newArtifact.setObjectKey(dstKey);
            newArtifact.setSizeBytes(srcArtifact.getSizeBytes());
            newArtifact.setSha256(srcArtifact.getSha256());
        }

        artifactManager.insert(newArtifact);
        copiedDeck.setArtifactId(newArtifact.getId());
        pptDeckManager.updateArtifactId(copiedDeck.getId(), newArtifact.getId());
    }

    private ActiveTurnVO loadActiveTurn(Long conversationId) {
        if (turnMapper == null) {
            return null;
        }
        ChatTurnPO activeTurn = turnMapper.selectOne(
                new LambdaQueryWrapper<ChatTurnPO>()
                        .eq(ChatTurnPO::getConversationId, conversationId)
                        .in(ChatTurnPO::getStatus, TurnStatusEnum.activeStatusCodes())
                        .orderByDesc(ChatTurnPO::getId)
                        .last("LIMIT 1"));
        if (activeTurn == null) {
            return null;
        }
        return new ActiveTurnVO(activeTurn.getId(), activeTurn.getStatus());
    }

    private LatestArtifactVO loadLatestArtifact(ChatConversationPO convPO, SiteDTO siteDTO) {
        if (AgentModeEnum.PPT.matches(convPO.getMode())) {
            return loadLatestPptArtifact(convPO);
        }
        ArtifactPO artifactPO = artifactManager.findOne(ArtifactQueryParam.builder()
                .conversationId(convPO.getId())
                .kind(ArtifactKindEnum.SITE_DIST.getCode())
                .status(ArtifactStatusEnum.READY.getDbCode())
                .orderByIdAsc(Boolean.FALSE)
                .limit(1)
                .build());
        if (artifactPO == null) {
            return null;
        }
        LatestArtifactVO vo = BeanCopyUtils.copy(artifactPO, LatestArtifactVO::new);
        vo.setArtifactId(artifactPO.getId());
        vo.setKind(ArtifactKindEnum.WEB_APP.getCode());
        vo.setStatus(artifactPO.getStatus() != null ? artifactPO.getStatus() : ArtifactStatusEnum.READY.getDbCode());

        Map<String, Object> meta = new LinkedHashMap<>(8);
        if (artifactPO.getMeta() != null) {
            meta.putAll(artifactPO.getMeta());
        }
        Long siteId = artifactPO.getSiteId() != null
                ? artifactPO.getSiteId()
                : (siteDTO != null ? siteDTO.getId() : null);
        Integer version = resolveArtifactVersion(meta, siteDTO);
        WebAgentProperties.Site siteProps = properties != null ? properties.getSite() : null;
        String previewUrl = SitePathUtils.previewUrl(siteProps, convPO.getUserId(), siteId, version);
        if (previewUrl == null && meta.get("previewUrl") instanceof String s && !s.isBlank()) {
            previewUrl = s;
        }

        if (siteId != null && !meta.containsKey("siteId")) {
            meta.put("siteId", siteId);
        }
        if (version != null && !meta.containsKey("version")) {
            meta.put("version", version);
        }
        if (!meta.containsKey("canPublish")) {
            meta.put("canPublish", Boolean.TRUE);
        }
        vo.setSiteId(siteId);
        vo.setVersion(version);
        vo.setPreviewUrl(previewUrl);
        vo.setDownloadUrl(null);
        vo.setMeta(meta);
        return vo;
    }

    private LatestArtifactVO loadLatestPptArtifact(ChatConversationPO convPO) {
        ArtifactPO artifactPO = artifactManager.findOne(ArtifactQueryParam.builder()
                .conversationId(convPO.getId())
                .kind(ArtifactKindEnum.PPT_FILE.getCode())
                .statuses(List.of(
                        ArtifactStatusEnum.GENERATING.getDbCode(),
                        ArtifactStatusEnum.READY.getDbCode()))
                .orderByIdAsc(Boolean.FALSE)
                .limit(1)
                .build());
        if (artifactPO == null) {
            return null;
        }
        LatestArtifactVO vo = BeanCopyUtils.copy(artifactPO, LatestArtifactVO::new);
        vo.setArtifactId(artifactPO.getId());
        vo.setKind(ArtifactKindEnum.PPT.getCode());
        vo.setStatus(artifactPO.getStatus() != null ? artifactPO.getStatus() : ArtifactStatusEnum.GENERATING.getDbCode());

        Map<String, Object> meta = new LinkedHashMap<>(8);
        if (artifactPO.getMeta() != null) {
            meta.putAll(artifactPO.getMeta());
        }
        PptDeckPO deck = pptDeckManager.findByConversationId(convPO.getId());
        if (deck != null) {
            meta.put("deckId", deck.getId());
            meta.put("deckStatus", deck.getStatus());
            meta.put("stage", deck.getStage());
            meta.put("themeId", deck.getThemeId());
            meta.put("revision", deck.getRevision());
            vo.setVersion(deck.getRevision());
        }
        if (vo.getVersion() == null && meta.get("revision") instanceof Number n) {
            vo.setVersion(n.intValue());
        }
        vo.setSiteId(null);
        vo.setPreviewUrl(null);
        vo.setDownloadUrl(ArtifactStatusEnum.READY.getDbCode().equals(artifactPO.getStatus())
                ? "/api/artifacts/" + artifactPO.getId() + "/download"
                : null);
        vo.setMeta(meta);
        return vo;
    }

    private static Integer resolveArtifactVersion(Map<String, Object> meta, SiteDTO siteDTO) {
        Object rawVer = meta.get("version");
        if (rawVer instanceof Number n) {
            return n.intValue();
        }
        return siteDTO != null ? siteDTO.getPreviewVersion() : null;
    }

    private Map<Long, Long> loadSiteIdMap(List<ChatConversationPO> convs) {
        if (convs == null || convs.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> taskConvIds = convs.stream()
                .filter(c -> AgentModeEnum.TASK.matches(c.getMode()))
                .map(ChatConversationPO::getId)
                .toList();
        if (taskConvIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<SitePO> sites = siteMapper.selectList(
                new LambdaQueryWrapper<SitePO>()
                        .select(SitePO::getId, SitePO::getConversationId)
                        .in(SitePO::getConversationId, taskConvIds));
        Map<Long, Long> map = new HashMap<>((int) (sites.size() / 0.75f) + 1);
        for (SitePO s : sites) {
            if (s.getConversationId() != null) {
                map.put(s.getConversationId(), s.getId());
            }
        }
        return map;
    }

    private static ConversationVO toConversationVO(ChatConversationPO convPO, Long siteId) {
        ConversationVO vo = BeanCopyUtils.copy(convPO, ConversationVO::new);
        vo.setSiteId(siteId);
        return vo;
    }

    private static String normalizeTitle(String rawTitle, String fallback) {
        if (rawTitle == null || rawTitle.isBlank()) {
            return fallback;
        }
        String trimmed = rawTitle.trim();
        return trimmed.length() > ChatConstant.MAX_TITLE_LENGTH
                ? trimmed.substring(0, ChatConstant.MAX_TITLE_LENGTH)
                : trimmed;
    }
}
