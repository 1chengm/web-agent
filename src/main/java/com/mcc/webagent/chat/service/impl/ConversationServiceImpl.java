package com.mcc.webagent.chat.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.chat.dto.CreateConversationDTO;
import com.mcc.webagent.chat.dto.ForkConversationDTO;
import com.mcc.webagent.chat.entity.ChatConversationDO;
import com.mcc.webagent.chat.entity.ChatMessageDO;
import com.mcc.webagent.chat.entity.ChatTurnDO;
import com.mcc.webagent.chat.mapper.ChatConversationMapper;
import com.mcc.webagent.chat.mapper.ChatMessageMapper;
import com.mcc.webagent.chat.mapper.ChatTurnMapper;
import com.mcc.webagent.chat.service.ConversationService;
import com.mcc.webagent.chat.vo.ConversationDetailVO;
import com.mcc.webagent.chat.vo.ConversationListVO;
import com.mcc.webagent.chat.vo.ConversationVO;
import com.mcc.webagent.chat.vo.MessageListVO;
import com.mcc.webagent.chat.vo.MessageVO;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.BeanCopyUtils;
import com.mcc.webagent.common.constant.ChatConsts;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.site.SiteService;
import com.mcc.webagent.site.SiteUrlBuilder;
import com.mcc.webagent.site.entity.ArtifactDO;
import com.mcc.webagent.site.entity.SiteDO;
import com.mcc.webagent.site.mapper.ArtifactMapper;
import com.mcc.webagent.site.mapper.SiteMapper;
import com.mcc.webagent.site.vo.LatestArtifactVO;
import com.mcc.webagent.site.vo.SiteVO;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * {@link ConversationService} 默认实现：通过 {@link BeanCopyUtils} 完成 DO 到 VO 属性拷贝，
 * 全程使用枚举消除状态与模式硬编码。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
public class ConversationServiceImpl implements ConversationService {

    private static final Logger logger = LoggerFactory.getLogger(ConversationServiceImpl.class);
    private static final int MAX_TRANSCRIPT_CHARS = 8000;
    private static final int FALLBACK_TRANSCRIPT_CHARS = 3000;
    private static final int MIN_SUMMARY_CHARS = 10;
    private static final long FORK_SUMMARY_TIMEOUT_SECONDS = 25L;

    private final ChatConversationMapper conversationMapper;
    private final ChatMessageMapper messageMapper;
    private final ChatTurnMapper turnMapper;
    private final ArtifactMapper artifactMapper;
    private final SiteMapper siteMapper;
    private final SiteService siteService;
    private final SiteUrlBuilder siteUrlBuilder;
    private final ModelFactory modelFactory;

    @Autowired
    public ConversationServiceImpl(
            ObjectProvider<ChatConversationMapper> conversationMapperProvider,
            ObjectProvider<ChatMessageMapper> messageMapperProvider,
            ObjectProvider<ChatTurnMapper> turnMapperProvider,
            ObjectProvider<ArtifactMapper> artifactMapperProvider,
            ObjectProvider<SiteMapper> siteMapperProvider,
            SiteService siteService,
            SiteUrlBuilder siteUrlBuilder,
            ModelFactory modelFactory) {
        this(
                conversationMapperProvider.getIfAvailable(),
                messageMapperProvider.getIfAvailable(),
                turnMapperProvider.getIfAvailable(),
                artifactMapperProvider.getIfAvailable(),
                siteMapperProvider.getIfAvailable(),
                siteService,
                siteUrlBuilder,
                modelFactory);
    }

    public ConversationServiceImpl(
            ChatConversationMapper conversationMapper,
            ChatMessageMapper messageMapper,
            ArtifactMapper artifactMapper,
            SiteMapper siteMapper,
            SiteService siteService,
            SiteUrlBuilder siteUrlBuilder,
            ModelFactory modelFactory) {
        this(conversationMapper, messageMapper, null, artifactMapper, siteMapper, siteService, siteUrlBuilder, modelFactory);
    }

    public ConversationServiceImpl(
            ChatConversationMapper conversationMapper,
            ChatMessageMapper messageMapper,
            ChatTurnMapper turnMapper,
            ArtifactMapper artifactMapper,
            SiteMapper siteMapper,
            SiteService siteService,
            SiteUrlBuilder siteUrlBuilder,
            ModelFactory modelFactory) {
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.turnMapper = turnMapper;
        this.artifactMapper = artifactMapper;
        this.siteMapper = siteMapper;
        this.siteService = siteService;
        this.siteUrlBuilder = siteUrlBuilder;
        this.modelFactory = modelFactory;
    }

    @Override
    public ConversationVO createConversation(Long userId, CreateConversationDTO request) {
        AgentModeEnum mode = resolveCreateMode(request != null ? request.getMode() : null);
        String title = normalizeTitle(request != null ? request.getTitle() : null, ChatConsts.DEFAULT_CONVERSATION_TITLE);
        ChatConversationDO convDO = insertConversationRecord(userId, mode, null, null, title);

        Long siteId = null;
        if (mode == AgentModeEnum.WEB_APP) {
            SiteDO siteDO = siteService.createForConversation(userId, convDO.getId(), title);
            siteId = siteDO.getId();
        }
        return toConversationVO(convDO, siteId);
    }

    @Override
    public ConversationListVO listConversations(Long userId, Integer pageParam, Integer sizeParam) {
        int page = (pageParam == null || pageParam < 1) ? 1 : pageParam;
        int size = (sizeParam == null || sizeParam < 1)
                ? ChatConsts.DEFAULT_PAGE_SIZE
                : Math.min(sizeParam, ChatConsts.MAX_PAGE_SIZE);
        long offset = (long) (page - 1) * size;

        Long totalObj = requireConversationMapper().selectCount(
                new LambdaQueryWrapper<ChatConversationDO>()
                        .eq(ChatConversationDO::getUserId, userId)
                        .eq(ChatConversationDO::getDeleted, Boolean.FALSE));
        long total = totalObj != null ? totalObj : 0L;

        // 分页 count 为 0 直接返回，减少一次无效明细查询
        if (total == 0L || offset >= total) {
            return new ConversationListVO(Collections.emptyList(), total);
        }

        List<ChatConversationDO> records = requireConversationMapper().selectList(
                new LambdaQueryWrapper<ChatConversationDO>()
                        .eq(ChatConversationDO::getUserId, userId)
                        .eq(ChatConversationDO::getDeleted, Boolean.FALSE)
                        .orderByDesc(ChatConversationDO::getLastMessageAt)
                        .orderByDesc(ChatConversationDO::getId)
                        .last("LIMIT " + size + " OFFSET " + offset));

        Map<Long, Long> convToSiteId = loadSiteIdMap(records);
        List<ConversationVO> items = new ArrayList<>(records.size());
        for (ChatConversationDO record : records) {
            items.add(toConversationVO(record, convToSiteId.get(record.getId())));
        }
        return new ConversationListVO(items, total);
    }

    @Override
    public ConversationDetailVO getConversationDetail(Long userId, Long conversationId) {
        ChatConversationDO convDO = requireOwnedConversation(userId, conversationId);
        SiteDO siteDO = siteService.findByConversationId(conversationId);
        SiteVO siteVO = siteService.toSiteVO(siteDO);
        LatestArtifactVO latestArtifact = loadLatestArtifact(convDO, siteDO);
        ConversationVO convVO = toConversationVO(convDO, siteDO != null ? siteDO.getId() : null);
        return new ConversationDetailVO(convVO, latestArtifact, siteVO);
    }

    @Override
    public MessageListVO getMessages(Long userId, Long conversationId, Long beforeId, Integer limitParam) {
        requireOwnedConversation(userId, conversationId);
        int limit = (limitParam == null || limitParam <= 0)
                ? ChatConsts.DEFAULT_MESSAGE_LIMIT
                : Math.min(limitParam, ChatConsts.MAX_MESSAGE_LIMIT);

        LambdaQueryWrapper<ChatMessageDO> query = new LambdaQueryWrapper<ChatMessageDO>()
                .eq(ChatMessageDO::getConversationId, conversationId);
        if (beforeId != null && beforeId > 0L) {
            query.lt(ChatMessageDO::getId, beforeId);
        }
        query.orderByDesc(ChatMessageDO::getId)
                .last("LIMIT " + (limit + 1));

        List<ChatMessageDO> rows = requireMessageMapper().selectList(query);
        boolean hasMore = rows.size() > limit;
        List<ChatMessageDO> pageRows = hasMore
                ? new ArrayList<>(rows.subList(0, limit))
                : new ArrayList<>(rows);
        Collections.reverse(pageRows);

        List<MessageVO> items = new ArrayList<>(pageRows.size());
        for (ChatMessageDO row : pageRows) {
            MessageVO vo = BeanCopyUtils.copy(row, MessageVO::new);
            if (vo.getBlocks() == null) {
                vo.setBlocks(Collections.emptyList());
            }
            items.add(vo);
        }
        return new MessageListVO(items, hasMore);
    }

    @Override
    public ConversationVO forkConversation(Long userId, Long sourceConversationId, ForkConversationDTO request) {
        String rawTargetMode = request != null ? request.getTargetMode() : null;
        Optional<AgentModeEnum> targetOpt = AgentModeEnum.fromCode(rawTargetMode);
        if (targetOpt.isEmpty() || !targetOpt.get().isMvpEnabled()) {
            throw ApiException.badRequest("不支持的派生目标模式：" + rawTargetMode);
        }
        AgentModeEnum targetMode = targetOpt.get();
        ChatConversationDO source = requireOwnedConversation(userId, sourceConversationId);

        List<ChatMessageDO> recentDesc = requireMessageMapper().selectList(
                new LambdaQueryWrapper<ChatMessageDO>()
                        .eq(ChatMessageDO::getConversationId, source.getId())
                        .orderByDesc(ChatMessageDO::getId)
                        .last("LIMIT " + ChatConsts.FORK_SAMPLE_MESSAGE_LIMIT));
        List<ChatMessageDO> chronological = new ArrayList<>(recentDesc);
        Collections.reverse(chronological);

        String seedContext = summarizeSeedContext(chronological);
        String suffix = targetMode == AgentModeEnum.WEB_APP ? "（应用）" : "（对话）";
        String baseTitle = source.getTitle() != null && !source.getTitle().isBlank()
                ? source.getTitle()
                : ChatConsts.DEFAULT_CONVERSATION_TITLE;
        String forkedTitle = normalizeTitle(baseTitle + " " + suffix, ChatConsts.DEFAULT_FORK_TITLE);

        ChatConversationDO forked = insertConversationRecord(userId, targetMode, source.getId(), seedContext, forkedTitle);

        Long siteId = null;
        if (targetMode == AgentModeEnum.WEB_APP) {
            SiteDO siteDO = siteService.createForConversation(userId, forked.getId(), forkedTitle);
            siteId = siteDO.getId();
        }
        return toConversationVO(forked, siteId);
    }

    @Override
    public void deleteConversation(Long userId, Long conversationId) {
        requireOwnedConversation(userId, conversationId);

        if (turnMapper != null) {
            Long activeTurnCount = turnMapper.selectCount(
                    new LambdaQueryWrapper<ChatTurnDO>()
                            .eq(ChatTurnDO::getConversationId, conversationId)
                            .in(ChatTurnDO::getStatus, TurnStatusEnum.activeStatusCodes()));
            if (activeTurnCount != null && activeTurnCount > 0L) {
                throw ApiException.conflict(
                        ErrorCodeEnum.TURN_ACTIVE_CONFLICT,
                        "当前会话有正在运行的任务，请先停止后再删除");
            }
        }

        OffsetDateTime now = OffsetDateTime.now();
        int updated = requireConversationMapper().update(
                null,
                new LambdaUpdateWrapper<ChatConversationDO>()
                        .eq(ChatConversationDO::getId, conversationId)
                        .eq(ChatConversationDO::getUserId, userId)
                        .eq(ChatConversationDO::getDeleted, Boolean.FALSE)
                        .set(ChatConversationDO::getDeleted, Boolean.TRUE)
                        .set(ChatConversationDO::getUpdatedAt, now));
        if (updated == 0) {
            throw ApiException.notFound("会话不存在：" + conversationId);
        }
        logger.info("Soft-deleted conversation: conversationId={}, userId={}", conversationId, userId);
    }

    @Override
    public ChatConversationDO requireOwnedConversation(Long userId, Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            throw ApiException.badRequest("会话 ID 非法");
        }
        ChatConversationDO convDO = requireConversationMapper().selectById(conversationId);
        if (convDO == null || Boolean.TRUE.equals(convDO.getDeleted())) {
            throw ApiException.notFound("会话不存在：" + conversationId);
        }
        if (!Objects.equals(userId, convDO.getUserId())) {
            throw ApiException.forbidden("无权访问会话：" + conversationId);
        }
        return convDO;
    }

    private AgentModeEnum resolveCreateMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return AgentModeEnum.CHAT;
        }
        Optional<AgentModeEnum> parsed = AgentModeEnum.fromCode(rawMode);
        if (parsed.isEmpty()) {
            throw ApiException.badRequest("无效的会话模式：" + rawMode);
        }
        AgentModeEnum mode = parsed.get();
        if (!mode.isMvpEnabled()) {
            throw ApiException.notImplemented("该模式暂未在 MVP 阶段开放：" + mode.getCode());
        }
        return mode;
    }

    private ChatConversationDO insertConversationRecord(
            Long userId,
            AgentModeEnum mode,
            Long parentConversationId,
            String seedContext,
            String title) {

        OffsetDateTime now = OffsetDateTime.now();
        ChatConversationDO convDO = new ChatConversationDO();
        convDO.setUserId(userId);
        convDO.setAgentId(mode.getAgentId());
        convDO.setMode(mode.getCode());
        convDO.setParentConversationId(parentConversationId);
        convDO.setSeedContext(seedContext);
        convDO.setTitle(title);
        convDO.setSessionId(ChatConsts.TEMP_SESSION_ID_PREFIX + UUID.randomUUID());
        convDO.setLastMessageAt(now);
        convDO.setMessageCount(0);
        convDO.setArchived(Boolean.FALSE);
        convDO.setDeleted(Boolean.FALSE);
        convDO.setCreatedAt(now);
        convDO.setUpdatedAt(now);

        requireConversationMapper().insert(convDO);
        convDO.setSessionId(ChatConsts.SESSION_ID_PREFIX + convDO.getId());
        requireConversationMapper().updateById(convDO);
        return convDO;
    }

    private String summarizeSeedContext(List<ChatMessageDO> messages) {
        if (messages == null || messages.isEmpty()) {
            return ChatConsts.EMPTY_FORK_SEED_CONTEXT;
        }
        String rawTranscript = buildTranscript(messages);
        if (rawTranscript.isEmpty()) {
            return ChatConsts.GENERIC_FORK_SEED_CONTEXT;
        }

        try {
            ModelSlotEnum slot = modelFactory.hasSlot(ModelSlotEnum.MEMORY)
                    ? ModelSlotEnum.MEMORY
                    : ModelSlotEnum.CHAT;
            Model model = modelFactory.getModel(slot);
            String prompt = """
                    请将以下前序对话浓缩为结构化需求与上下文摘要，供派生后的新模式会话首轮自动衔接。
                    务必完整保留所有专有名词、品牌名、特定标识/口令、功能点与用户偏好，字数控制在 600 字以内。

                    前序对话：
                    """ + rawTranscript;

            List<ChatResponse> responses = model.stream(
                            List.of(Msg.builder().role(MsgRole.USER).textContent(prompt).build()),
                            Collections.emptyList(),
                            GenerateOptions.builder().build())
                    .collectList()
                    .block(Duration.ofSeconds(FORK_SUMMARY_TIMEOUT_SECONDS));

            String summary = collectResponseText(responses);
            if (summary.length() >= MIN_SUMMARY_CHARS) {
                return summary;
            }
        } catch (Exception e) {
            logger.warn("派生会话模型摘要失败，降级使用原始对话节选：{}", e.getMessage());
        }
        return rawTranscript.length() > FALLBACK_TRANSCRIPT_CHARS
                ? rawTranscript.substring(0, FALLBACK_TRANSCRIPT_CHARS)
                : rawTranscript;
    }

    private static String buildTranscript(List<ChatMessageDO> messages) {
        StringBuilder transcript = new StringBuilder();
        for (ChatMessageDO m : messages) {
            String text = extractMessageText(m);
            if (text.isBlank()) {
                continue;
            }
            transcript.append('[').append(m.getRole()).append("]: ").append(text).append('\n');
            if (transcript.length() > MAX_TRANSCRIPT_CHARS) {
                break;
            }
        }
        return transcript.toString().trim();
    }

    private static String collectResponseText(List<ChatResponse> responses) {
        if (responses == null || responses.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (ChatResponse resp : responses) {
            if (resp.getContent() == null) {
                continue;
            }
            for (ContentBlock block : resp.getContent()) {
                if (block instanceof TextBlock tb && tb.getText() != null) {
                    sb.append(tb.getText());
                }
            }
        }
        return sb.toString().trim();
    }

    private static String extractMessageText(ChatMessageDO message) {
        if (message.getBlocks() != null && !message.getBlocks().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> block : message.getBlocks()) {
                if (MessageBlockTypeEnum.TEXT.matches(block.get("type")) && block.get("text") != null) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(block.get("text"));
                }
            }
            if (!sb.isEmpty()) {
                return sb.toString().trim();
            }
        }
        return message.getTextPreview() != null ? message.getTextPreview().trim() : "";
    }

    private LatestArtifactVO loadLatestArtifact(ChatConversationDO convDO, SiteDO siteDO) {
        if (artifactMapper == null) {
            return null;
        }
        List<ArtifactDO> artifacts = artifactMapper.selectList(
                new LambdaQueryWrapper<ArtifactDO>()
                        .eq(ArtifactDO::getConversationId, convDO.getId())
                        .eq(ArtifactDO::getKind, ArtifactKindEnum.SITE_DIST.getCode())
                        .eq(ArtifactDO::getStatus, ArtifactStatusEnum.READY.getDbCode())
                        .orderByDesc(ArtifactDO::getCreatedAt)
                        .orderByDesc(ArtifactDO::getId)
                        .last("LIMIT 1"));

        if (artifacts.isEmpty()) {
            return null;
        }
        ArtifactDO artifactDO = artifacts.get(0);
        LatestArtifactVO vo = BeanCopyUtils.copy(artifactDO, LatestArtifactVO::new);
        vo.setArtifactId(artifactDO.getId());
        vo.setKind(ArtifactKindEnum.WEB_APP.getCode());
        vo.setStatus(artifactDO.getStatus() != null ? artifactDO.getStatus() : ArtifactStatusEnum.READY.getDbCode());

        Map<String, Object> meta = new LinkedHashMap<>(8);
        if (artifactDO.getMeta() != null) {
            meta.putAll(artifactDO.getMeta());
        }
        Long siteId = artifactDO.getSiteId() != null
                ? artifactDO.getSiteId()
                : (siteDO != null ? siteDO.getId() : null);
        Integer version = resolveArtifactVersion(meta, siteDO);
        String previewUrl = meta.get("previewUrl") instanceof String s && !s.isBlank()
                ? s
                : siteUrlBuilder.previewUrl(convDO.getUserId(), siteId, version);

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

    private static Integer resolveArtifactVersion(Map<String, Object> meta, SiteDO siteDO) {
        Object rawVer = meta.get("version");
        if (rawVer instanceof Number n) {
            return n.intValue();
        }
        return siteDO != null ? siteDO.getPreviewVersion() : null;
    }

    private Map<Long, Long> loadSiteIdMap(List<ChatConversationDO> convs) {
        if (siteMapper == null || convs == null || convs.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> webAppConvIds = convs.stream()
                .filter(c -> AgentModeEnum.WEB_APP.matches(c.getMode()))
                .map(ChatConversationDO::getId)
                .toList();
        if (webAppConvIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<SiteDO> sites = siteMapper.selectList(
                new LambdaQueryWrapper<SiteDO>()
                        .select(SiteDO::getId, SiteDO::getConversationId)
                        .in(SiteDO::getConversationId, webAppConvIds));
        Map<Long, Long> map = new HashMap<>((int) (sites.size() / 0.75f) + 1);
        for (SiteDO s : sites) {
            if (s.getConversationId() != null) {
                map.put(s.getConversationId(), s.getId());
            }
        }
        return map;
    }

    private static ConversationVO toConversationVO(ChatConversationDO convDO, Long siteId) {
        ConversationVO vo = BeanCopyUtils.copy(convDO, ConversationVO::new);
        vo.setSiteId(siteId);
        return vo;
    }

    private static String normalizeTitle(String rawTitle, String fallback) {
        if (rawTitle == null || rawTitle.isBlank()) {
            return fallback;
        }
        String trimmed = rawTitle.trim();
        return trimmed.length() > ChatConsts.MAX_TITLE_LENGTH
                ? trimmed.substring(0, ChatConsts.MAX_TITLE_LENGTH)
                : trimmed;
    }

    private ChatConversationMapper requireConversationMapper() {
        if (conversationMapper == null) {
            throw new IllegalStateException("ChatConversationMapper 不可用");
        }
        return conversationMapper;
    }

    private ChatMessageMapper requireMessageMapper() {
        if (messageMapper == null) {
            throw new IllegalStateException("ChatMessageMapper 不可用");
        }
        return messageMapper;
    }
}
