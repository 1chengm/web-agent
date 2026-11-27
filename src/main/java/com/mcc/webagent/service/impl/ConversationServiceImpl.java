package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.common.util.SitePathUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.mapper.SiteMapper;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.ConversationPageParam;
import com.mcc.webagent.model.param.MessageQueryParam;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.po.SitePO;
import com.mcc.webagent.model.request.CreateConversationRequest;
import com.mcc.webagent.model.request.ForkConversationRequest;
import com.mcc.webagent.model.vo.ConversationDetailVO;
import com.mcc.webagent.model.vo.ConversationListVO;
import com.mcc.webagent.model.vo.ConversationVO;
import com.mcc.webagent.model.vo.LatestArtifactVO;
import com.mcc.webagent.model.vo.MessageListVO;
import com.mcc.webagent.model.vo.MessageVO;
import com.mcc.webagent.model.vo.SiteVO;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.SiteService;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * {@link ConversationService} 默认实现：通过 {@link BeanCopyUtils} 完成 PO 到 DTO/VO 转换，
 * 全程使用枚举消除状态与模式硬编码。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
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
    private final WebAgentProperties properties;
    private final ModelFactory modelFactory;

    @Override
    public ConversationVO createConversation(Long userId, CreateConversationRequest request) {
        AgentModeEnum mode = resolveCreateMode(request != null ? request.getMode() : null);
        String title = normalizeTitle(request != null ? request.getTitle() : null, ChatConstant.DEFAULT_CONVERSATION_TITLE);
        ChatConversationPO convPO = insertConversationRecord(userId, mode, null, null, title);

        Long siteId = null;
        if (mode == AgentModeEnum.WEB_APP) {
            SiteDTO siteDTO = siteService.createForConversation(userId, convPO.getId(), title);
            siteId = siteDTO.getId();
        }
        return toConversationVO(convPO, siteId);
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
        ChatConversationPO convPO = requireOwnedConversationPO(userId, conversationId);
        SiteDTO siteDTO = siteService.findByConversationId(conversationId);
        SiteVO siteVO = siteService.toSiteVO(siteDTO);
        LatestArtifactVO latestArtifact = loadLatestArtifact(convPO, siteDTO);
        ConversationVO convVO = toConversationVO(convPO, siteDTO != null ? siteDTO.getId() : null);
        return new ConversationDetailVO(convVO, latestArtifact, siteVO);
    }

    @Override
    public MessageListVO getMessages(MessageQueryParam param) {
        requireOwnedConversationPO(param.getUserId(), param.getConversationId());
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

        List<MessageVO> items = new ArrayList<>(pageRows.size());
        for (ChatMessagePO row : pageRows) {
            MessageVO vo = BeanCopyUtils.copy(row, MessageVO::new);
            if (vo.getBlocks() == null) {
                vo.setBlocks(Collections.emptyList());
            }
            items.add(vo);
        }
        return new MessageListVO(items, hasMore);
    }

    @Override
    public ConversationVO forkConversation(Long userId, Long sourceConversationId, ForkConversationRequest request) {
        String rawTargetMode = request != null ? request.getTargetMode() : null;
        Optional<AgentModeEnum> targetOpt = AgentModeEnum.fromCode(rawTargetMode);
        if (targetOpt.isEmpty() || !targetOpt.get().isMvpEnabled()) {
            throw BusinessException.badRequest("不支持的派生目标模式：" + rawTargetMode);
        }
        AgentModeEnum targetMode = targetOpt.get();
        ChatConversationPO source = requireOwnedConversationPO(userId, sourceConversationId);

        List<ChatMessagePO> recentDesc = messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessagePO>()
                        .eq(ChatMessagePO::getConversationId, source.getId())
                        .orderByDesc(ChatMessagePO::getId)
                        .last("LIMIT " + ChatConstant.FORK_SAMPLE_MESSAGE_LIMIT));
        List<ChatMessagePO> chronological = new ArrayList<>(recentDesc);
        Collections.reverse(chronological);

        String seedContext = summarizeSeedContext(chronological);
        String suffix = targetMode == AgentModeEnum.WEB_APP ? "（应用）" : "（对话）";
        String baseTitle = source.getTitle() != null && !source.getTitle().isBlank()
                ? source.getTitle()
                : ChatConstant.DEFAULT_CONVERSATION_TITLE;
        String forkedTitle = normalizeTitle(baseTitle + " " + suffix, ChatConstant.DEFAULT_FORK_TITLE);

        ChatConversationPO forked = insertConversationRecord(userId, targetMode, source.getId(), seedContext, forkedTitle);

        Long siteId = null;
        if (targetMode == AgentModeEnum.WEB_APP) {
            SiteDTO siteDTO = siteService.createForConversation(userId, forked.getId(), forkedTitle);
            siteId = siteDTO.getId();
        }
        return toConversationVO(forked, siteId);
    }

    @Override
    public void deleteConversation(Long userId, Long conversationId) {
        requireOwnedConversationPO(userId, conversationId);

        Long activeTurnCount = turnMapper.selectCount(
                new LambdaQueryWrapper<ChatTurnPO>()
                        .eq(ChatTurnPO::getConversationId, conversationId)
                        .in(ChatTurnPO::getStatus, TurnStatusEnum.activeStatusCodes()));
        if (activeTurnCount != null && activeTurnCount > 0L) {
            throw BusinessException.conflict(
                    ErrorCodeEnum.TURN_ACTIVE_CONFLICT,
                    "当前会话有正在运行的任务，请先停止后再删除");
        }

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
        logger.info("Soft-deleted conversation: conversationId={}, userId={}", conversationId, userId);
    }

    @Override
    public ConversationDTO requireOwnedConversation(Long userId, Long conversationId) {
        return BeanCopyUtils.copy(requireOwnedConversationPO(userId, conversationId), ConversationDTO::new);
    }

    private ChatConversationPO requireOwnedConversationPO(Long userId, Long conversationId) {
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

    private ChatConversationPO insertConversationRecord(
            Long userId,
            AgentModeEnum mode,
            Long parentConversationId,
            String seedContext,
            String title) {

        OffsetDateTime now = OffsetDateTime.now();
        ChatConversationPO convPO = new ChatConversationPO();
        convPO.setUserId(userId);
        convPO.setAgentId(mode.getAgentId());
        convPO.setMode(mode.getCode());
        convPO.setParentConversationId(parentConversationId);
        convPO.setSeedContext(seedContext);
        convPO.setTitle(title);
        convPO.setSessionId(ChatConstant.TEMP_SESSION_ID_PREFIX + UUID.randomUUID());
        convPO.setLastMessageAt(now);
        convPO.setMessageCount(0);
        convPO.setArchived(Boolean.FALSE);
        convPO.setDeleted(Boolean.FALSE);
        convPO.setCreatedAt(now);
        convPO.setUpdatedAt(now);

        conversationMapper.insert(convPO);
        convPO.setSessionId(ChatConstant.SESSION_ID_PREFIX + convPO.getId());
        conversationMapper.updateById(convPO);
        return convPO;
    }

    private String summarizeSeedContext(List<ChatMessagePO> messages) {
        if (messages == null || messages.isEmpty()) {
            return ChatConstant.EMPTY_FORK_SEED_CONTEXT;
        }
        String rawTranscript = buildTranscript(messages);
        if (rawTranscript.isEmpty()) {
            return ChatConstant.GENERIC_FORK_SEED_CONTEXT;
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

    private static String buildTranscript(List<ChatMessagePO> messages) {
        StringBuilder transcript = new StringBuilder();
        for (ChatMessagePO m : messages) {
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

    private static String extractMessageText(ChatMessagePO message) {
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

    private LatestArtifactVO loadLatestArtifact(ChatConversationPO convPO, SiteDTO siteDTO) {
        List<ArtifactPO> artifacts = artifactMapper.selectList(
                new LambdaQueryWrapper<ArtifactPO>()
                        .eq(ArtifactPO::getConversationId, convPO.getId())
                        .eq(ArtifactPO::getKind, ArtifactKindEnum.SITE_DIST.getCode())
                        .eq(ArtifactPO::getStatus, ArtifactStatusEnum.READY.getDbCode())
                        .orderByDesc(ArtifactPO::getCreatedAt)
                        .orderByDesc(ArtifactPO::getId)
                        .last("LIMIT 1"));

        if (artifacts.isEmpty()) {
            return null;
        }
        ArtifactPO artifactPO = artifacts.get(0);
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
        String previewUrl = meta.get("previewUrl") instanceof String s && !s.isBlank()
                ? s
                : SitePathUtils.previewUrl(siteProps, convPO.getUserId(), siteId, version);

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
        List<Long> webAppConvIds = convs.stream()
                .filter(c -> AgentModeEnum.WEB_APP.matches(c.getMode()))
                .map(ChatConversationPO::getId)
                .toList();
        if (webAppConvIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<SitePO> sites = siteMapper.selectList(
                new LambdaQueryWrapper<SitePO>()
                        .select(SitePO::getId, SitePO::getConversationId)
                        .in(SitePO::getConversationId, webAppConvIds));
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
