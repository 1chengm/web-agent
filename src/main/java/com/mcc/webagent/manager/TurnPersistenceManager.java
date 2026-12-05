package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.FinishReasonEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.MessageRoleEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.enums.ToolCallStatusEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.mapper.ToolCallLogMapper;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.param.MessageDeltaQueryParam;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.po.PptDeckPO;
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
import java.util.regex.Pattern;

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
    private static final Pattern LEADING_SPEAKER_PREFIX_PATTERN = Pattern.compile("^\\[发言人:\\s*[^\\]]*]\\s*");

    private final ChatConversationMapper conversationMapper;
    private final ChatTurnMapper turnMapper;
    private final ChatMessageMapper messageMapper;
    private final ToolCallLogMapper toolCallLogMapper;
    private final ArtifactMapper artifactMapper;
    private final PptDeckMapper pptDeckMapper;

    /**
     * 应用就绪后将进程重启前残留的 RUNNING 轮次标记为 ERROR，
     * 并同步将孤儿 {@code ppt_deck.status = 'RUNNING'} 按进度收敛为 {@code PAUSED} / {@code OUTLINE_DRAFT} / {@code FAILED}。
     */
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
        reconcileOrphanPptDecks();
    }

    private void reconcileOrphanPptDecks() {
        if (pptDeckMapper == null) {
            return;
        }
        try {
            List<PptDeckPO> runningDecks = pptDeckMapper.selectList(
                    new LambdaQueryWrapper<PptDeckPO>()
                            .eq(PptDeckPO::getStatus, PptDeckStatusEnum.RUNNING.getCode()));
            if (runningDecks == null || runningDecks.isEmpty()) {
                return;
            }
            OffsetDateTime now = OffsetDateTime.now();
            for (PptDeckPO deck : runningDecks) {
                boolean hasGeneratedSlides = hasGeneratedSlides(deck.getSlidesJson());
                boolean hasOutline = deck.getOutlineJson() != null
                        && deck.getOutlineJson().getSlides() != null
                        && !deck.getOutlineJson().getSlides().isEmpty();

                PptDeckStatusEnum nextStatus;
                String nextError = null;
                if (hasGeneratedSlides) {
                    nextStatus = PptDeckStatusEnum.PAUSED;
                } else if (hasOutline) {
                    nextStatus = PptDeckStatusEnum.OUTLINE_DRAFT;
                } else {
                    nextStatus = PptDeckStatusEnum.FAILED;
                    nextError = RESTART_ERROR_CODE;
                }
                pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                        .eq(PptDeckPO::getId, deck.getId())
                        .eq(PptDeckPO::getStatus, PptDeckStatusEnum.RUNNING.getCode())
                        .set(PptDeckPO::getStatus, nextStatus.getCode())
                        .set(PptDeckPO::getErrorMsg, nextError)
                        .set(PptDeckPO::getUpdatedAt, now));
            }
            logger.warn("已将 {} 个因进程重启滞留 RUNNING 的 ppt_deck 完成状态自愈", runningDecks.size());
        } catch (Exception e) {
            logger.warn("启动自愈清理孤儿 ppt_deck 失败：{}", e.getMessage());
        }
    }

    private static boolean hasGeneratedSlides(List<PptSlideDTO> slides) {
        if (slides == null || slides.isEmpty()) {
            return false;
        }
        for (PptSlideDTO slide : slides) {
            if (slide != null && (PptSlideStatusEnum.READY.matches(slide.getStatus())
                    || PptSlideStatusEnum.FALLBACK.matches(slide.getStatus()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 校验本轮挂载的上传附件均属于当前用户且 {@code kind == 'upload'}，
     * 禁止盗用已绑定其他会话的附件，并将草稿态上传（{@code conversation_id == null}）原地回填至当前会话。
     */
    public List<Long> validateAndBindUploadAttachments(
            Long userId, Long conversationId, List<Long> attachmentIds) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> bound = new java.util.ArrayList<>(attachmentIds.size());
        for (Long artifactId : attachmentIds) {
            if (artifactId == null || artifactId <= 0L || bound.contains(artifactId)) {
                continue;
            }
            ArtifactPO artifact = artifactMapper.selectById(artifactId);
            if (artifact == null) {
                throw BusinessException.notFound("上传附件不存在：" + artifactId);
            }
            if (!Objects.equals(userId, artifact.getUserId())) {
                throw BusinessException.forbidden("无权引用他人上传的附件：" + artifactId);
            }
            if (!ArtifactKindEnum.UPLOAD.getCode().equals(artifact.getKind())) {
                throw BusinessException.forbidden("仅允许引用用户上传类附件：" + artifactId);
            }
            if (artifact.getConversationId() != null
                    && !Objects.equals(artifact.getConversationId(), conversationId)) {
                throw BusinessException.forbidden("该附件已绑定其他会话，禁止跨会话引用：" + artifactId);
            }
            if (artifact.getConversationId() == null) {
                artifactMapper.update(null, new LambdaUpdateWrapper<ArtifactPO>()
                        .eq(ArtifactPO::getId, artifactId)
                        .eq(ArtifactPO::getUserId, userId)
                        .isNull(ArtifactPO::getConversationId)
                        .set(ArtifactPO::getConversationId, conversationId));
            }
            bound.add(artifactId);
        }
        return bound;
    }

    /**
     * 基于已校验归属的附件产物 ID 列表构建用户消息中的 {@code attachment} 结构化块（供历史气泡展示与编辑重答继承）。
     */
    public Map<String, Object> buildAttachmentBlock(List<Long> boundAttachmentIds) {
        if (boundAttachmentIds == null || boundAttachmentIds.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> items = new java.util.ArrayList<>(boundAttachmentIds.size());
        for (Long id : boundAttachmentIds) {
            if (id == null || id <= 0L) {
                continue;
            }
            ArtifactPO artifact = artifactMapper.selectById(id);
            if (artifact == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>(4);
            item.put("artifactId", artifact.getId());
            item.put("filename", artifact.getFilename() != null && !artifact.getFilename().isBlank()
                    ? artifact.getFilename()
                    : (artifact.getTitle() != null ? artifact.getTitle() : "参考文档"));
            item.put("contentType", artifact.getContentType() != null ? artifact.getContentType() : "");
            item.put("sizeBytes", artifact.getSizeBytes() != null ? artifact.getSizeBytes() : 0L);
            items.add(item);
        }
        if (items.isEmpty()) {
            return null;
        }
        Map<String, Object> block = new LinkedHashMap<>(2);
        block.put("type", MessageBlockTypeEnum.ATTACHMENT.getCode());
        block.put("items", items);
        return block;
    }

    /**
     * 构造可选的 IM 群聊发言人元数据块（用于前端历史气泡展示，不污染正文内容与自动会话标题）。
     */
    public Map<String, Object> buildSenderBlock(String speakerLabel, String channelType) {
        if (speakerLabel == null || speakerLabel.isBlank()) {
            return null;
        }
        Map<String, Object> block = new LinkedHashMap<>(4);
        block.put("type", MessageBlockTypeEnum.SENDER.getCode());
        block.put("label", speakerLabel.trim());
        if (channelType != null && !channelType.isBlank()) {
            block.put("channel", channelType.trim());
        }
        return block;
    }

    /**
     * 从历史用户消息 {@code blocks} 中提取附件产物 ID 列表（供 {@code editLastTurn} 继承附件上下文）。
     */
    public List<Long> extractAttachmentIdsFromBlocks(List<Map<String, Object>> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> ids = new java.util.ArrayList<>();
        for (Map<String, Object> block : blocks) {
            if (block == null || !MessageBlockTypeEnum.ATTACHMENT.matches(block.get("type"))) {
                continue;
            }
            Object rawItems = block.get("items");
            if (!(rawItems instanceof List<?> list)) {
                continue;
            }
            for (Object entry : list) {
                if (!(entry instanceof Map<?, ?> map)) {
                    continue;
                }
                Object rawId = map.get("artifactId");
                long parsed = 0L;
                if (rawId instanceof Number n) {
                    parsed = n.longValue();
                } else if (rawId != null) {
                    try {
                        parsed = Long.parseLong(String.valueOf(rawId).trim());
                    } catch (NumberFormatException ignored) {
                        parsed = 0L;
                    }
                }
                if (parsed > 0L && !ids.contains(parsed)) {
                    ids.add(parsed);
                }
            }
        }
        return ids;
    }

    /**
     * 判断指定会话是否存在运行中或等待人工确认的活跃轮次。
     *
     * @param conversationId 会话 ID
     * @return 若存在活跃轮次返回 {@code true}
     */
    public boolean hasActiveTurn(Long conversationId) {
        Long count = turnMapper.selectCount(new LambdaQueryWrapper<ChatTurnPO>()
                .eq(ChatTurnPO::getConversationId, conversationId)
                .in(ChatTurnPO::getStatus, TurnStatusEnum.activeStatusCodes()));
        return count != null && count > 0L;
    }

    /**
     * 写入新的运行中轮次记录并记录本轮执行前的 AgentState 上下文水位。
     */
    public ChatTurnPO insertRunningTurn(
            Long conversationId,
            Long userId,
            AgentModeEnum mode,
            String modelId,
            Integer beforeContextSize) {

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
        turnPO.setBeforeContextSize(beforeContextSize);
        turnPO.setCreatedAt(OffsetDateTime.now());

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

    public void insertUserMessage(
            ConversationDTO conv,
            Long turnId,
            String content) {
        insertUserMessage(conv, turnId, content, Collections.emptyList());
    }

    public void insertUserMessage(
            ConversationDTO conv,
            Long turnId,
            String content,
            Map<String, Object> selectionBlock) {
        List<Map<String, Object>> prefix = selectionBlock != null
                ? List.of(selectionBlock)
                : Collections.emptyList();
        insertUserMessage(conv, turnId, content, prefix);
    }

    public void insertUserMessage(
            ConversationDTO conv,
            Long turnId,
            String content,
            List<Map<String, Object>> prefixBlocks) {

        OffsetDateTime now = OffsetDateTime.now();

        Map<String, Object> userBlock = new LinkedHashMap<>(4);
        userBlock.put("type", MessageBlockTypeEnum.TEXT.getCode());
        userBlock.put("source", EventSourceEnum.MAIN.getCode());
        userBlock.put("text", content);

        List<Map<String, Object>> messageBlocks = new java.util.ArrayList<>(
                (prefixBlocks != null ? prefixBlocks.size() : 0) + 1);
        if (prefixBlocks != null) {
            for (Map<String, Object> pb : prefixBlocks) {
                if (pb != null && !pb.isEmpty()) {
                    messageBlocks.add(pb);
                }
            }
        }
        messageBlocks.add(userBlock);

        ChatMessagePO userMessage = new ChatMessagePO();
        userMessage.setConversationId(conv.getId());
        userMessage.setTurnId(turnId);
        userMessage.setRole(MessageRoleEnum.USER.getCode());
        userMessage.setBlocks(messageBlocks);
        userMessage.setTextPreview(truncatePreview(content));
        userMessage.setInherited(Boolean.FALSE);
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

    public Long insertAssistantMessage(
            Long conversationId,
            Long turnId,
            List<Map<String, Object>> blocks,
            String textPreview,
            FinishReasonEnum finishReason) {

        OffsetDateTime now = OffsetDateTime.now();
        ChatMessagePO assistantMsg = new ChatMessagePO();
        assistantMsg.setConversationId(conversationId);
        assistantMsg.setTurnId(turnId);
        assistantMsg.setRole(MessageRoleEnum.ASSISTANT.getCode());
        assistantMsg.setBlocks(blocks != null ? blocks : Collections.emptyList());
        assistantMsg.setTextPreview(textPreview);
        assistantMsg.setFinishReason(finishReason.getCode());
        assistantMsg.setInherited(Boolean.FALSE);
        assistantMsg.setCreatedAt(now);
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
                        .set(ChatConversationPO::getLastMessageAt, now)
                        .set(ChatConversationPO::getUpdatedAt, now)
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
            Integer afterContextSize) {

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
                        .set(ChatTurnPO::getAfterContextSize, afterContextSize)
                        .set(ChatTurnPO::getFinishedAt, OffsetDateTime.now()));
    }

    public void updateTurnStopped(Long turnId) {
        turnMapper.update(
                null,
                new LambdaUpdateWrapper<ChatTurnPO>()
                        .eq(ChatTurnPO::getId, turnId)
                        .in(ChatTurnPO::getStatus, TurnStatusEnum.activeStatusCodes())
                        .set(ChatTurnPO::getStatus, TurnStatusEnum.STOPPED.getCode())
                        .set(ChatTurnPO::getFinishedAt, OffsetDateTime.now()));
    }

    public void updateLastSeq(Long turnId, int lastSeq) {
        turnMapper.update(
                null,
                new LambdaUpdateWrapper<ChatTurnPO>()
                        .eq(ChatTurnPO::getId, turnId)
                        .set(ChatTurnPO::getLastSeq, lastSeq));
    }

    public ChatTurnPO findOwnedTurnById(Long userId, Long turnId) {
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

    /**
     * 查询指定会话最新一条用户消息（{@code role = 'user'}）。
     *
     * @param conversationId 会话 ID
     * @return 最新用户消息，不存在时返回 {@code null}
     */
    public ChatMessagePO findLastUserMessage(Long conversationId) {
        List<ChatMessagePO> rows = messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessagePO>()
                        .eq(ChatMessagePO::getConversationId, conversationId)
                        .eq(ChatMessagePO::getRole, MessageRoleEnum.USER.getCode())
                        .orderByDesc(ChatMessagePO::getId)
                        .last("LIMIT 1"));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 按时间正序查询指定消息 ID 之前的全部历史消息（供回滚兜底重建上下文使用）。
     *
     * @param conversationId  会话 ID
     * @param beforeMessageId 截断消息 ID（不包含）
     * @return 历史消息列表
     */
    public List<ChatMessagePO> listMessagesBefore(Long conversationId, Long beforeMessageId) {
        return messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessagePO>()
                        .eq(ChatMessagePO::getConversationId, conversationId)
                        .lt(ChatMessagePO::getId, beforeMessageId)
                        .orderByAsc(ChatMessagePO::getId));
    }

    /**
     * 查询指定会话最近 {@code limit} 条消息，并按时间正序（{@code id ASC}）返回（供主干 Inline 注入与 Router 上下文使用）。
     *
     * @param conversationId 会话 ID
     * @param limit          最大消息条数
     * @return 按时间正序排列的近期消息列表
     */
    public List<ChatMessagePO> listRecentMessages(Long conversationId, int limit) {
        if (conversationId == null || conversationId <= 0L || limit <= 0) {
            return Collections.emptyList();
        }
        int safeLimit = Math.min(limit, ChatConstant.MAX_MESSAGE_LIMIT);
        List<ChatMessagePO> rows = messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessagePO>()
                        .eq(ChatMessagePO::getConversationId, conversationId)
                        .orderByDesc(ChatMessagePO::getId)
                        .last("LIMIT " + safeLimit));
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        List<ChatMessagePO> ordered = new java.util.ArrayList<>(rows);
        Collections.reverse(ordered);
        return ordered;
    }

    /**
     * 查询指定会话中 {@code id > afterMessageId} 的最新若干条增量消息并按时间正序返回
     * （当 {@code afterMessageId == null} 时直接返回空列表）。
     *
     * @param param 增量消息查询参数对象
     * @return 按时间正序排列的增量消息列表
     */
    public List<ChatMessagePO> listMessagesAfterId(MessageDeltaQueryParam param) {
        if (param == null
                || param.getConversationId() == null
                || param.getConversationId() <= 0L
                || param.getAfterMessageId() == null
                || param.getAfterMessageId() < 0L
                || param.getLimit() <= 0) {
            return Collections.emptyList();
        }
        int safeLimit = Math.min(param.getLimit(), ChatConstant.MAX_MESSAGE_LIMIT);
        List<ChatMessagePO> rows = messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessagePO>()
                        .eq(ChatMessagePO::getConversationId, param.getConversationId())
                        .gt(ChatMessagePO::getId, param.getAfterMessageId())
                        .orderByDesc(ChatMessagePO::getId)
                        .last("LIMIT " + safeLimit));
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        List<ChatMessagePO> ordered = new java.util.ArrayList<>(rows);
        Collections.reverse(ordered);
        return ordered;
    }

    /**
     * 查询指定会话最新一条消息的主键 ID（无消息时返回 {@code 0L}）。
     *
     * @param conversationId 会话 ID
     * @return 最新消息 ID，无消息时返回 {@code 0L}
     */
    public Long findLatestMessageId(Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            return 0L;
        }
        List<ChatMessagePO> rows = messageMapper.selectList(
                new LambdaQueryWrapper<ChatMessagePO>()
                        .select(ChatMessagePO::getId)
                        .eq(ChatMessagePO::getConversationId, conversationId)
                        .orderByDesc(ChatMessagePO::getId)
                        .last("LIMIT 1"));
        if (rows == null || rows.isEmpty() || rows.get(0) == null || rows.get(0).getId() == null) {
            return 0L;
        }
        return rows.get(0).getId();
    }

    /**
     * 向常驻主干会话写入一条分支任务里程碑回流摘要消息（{@code role = ASSISTANT}、{@code turnId = null}、
     * {@code finishReason = STOP}），并原子递增 {@code message_count} 与刷新 {@code last_message_at}（不修改会话标题）。
     *
     * @param conversationId 目标主干会话 ID
     * @param noteText       精简里程碑摘要正文
     * @return 新写入消息的主键 ID，入参非法时返回 {@code null}
     */
    public Long insertMilestoneNoteMessage(Long conversationId, String noteText) {
        if (conversationId == null || conversationId <= 0L || noteText == null || noteText.isBlank()) {
            return null;
        }
        String trimmed = noteText.trim();
        OffsetDateTime now = OffsetDateTime.now();

        Map<String, Object> textBlock = new LinkedHashMap<>(4);
        textBlock.put("type", MessageBlockTypeEnum.TEXT.getCode());
        textBlock.put("source", EventSourceEnum.MAIN.getCode());
        textBlock.put("text", trimmed);

        ChatMessagePO noteMsg = new ChatMessagePO();
        noteMsg.setConversationId(conversationId);
        noteMsg.setTurnId(null);
        noteMsg.setRole(MessageRoleEnum.ASSISTANT.getCode());
        noteMsg.setBlocks(List.of(textBlock));
        noteMsg.setTextPreview(truncatePreview(trimmed));
        noteMsg.setFinishReason(FinishReasonEnum.STOP.getCode());
        noteMsg.setInherited(Boolean.FALSE);
        noteMsg.setCreatedAt(now);
        messageMapper.insert(noteMsg);

        conversationMapper.update(
                null,
                new LambdaUpdateWrapper<ChatConversationPO>()
                        .eq(ChatConversationPO::getId, conversationId)
                        .setSql("message_count = COALESCE(message_count, 0) + 1")
                        .set(ChatConversationPO::getLastMessageAt, now)
                        .set(ChatConversationPO::getUpdatedAt, now));
        return noteMsg.getId();
    }

    /**
     * 按主键查询轮次记录（不存在或入参为空返回 {@code null}）。
     *
     * @param turnId 轮次 ID
     * @return 轮次持久化对象
     */
    public ChatTurnPO findTurnById(Long turnId) {
        if (turnId == null || turnId <= 0L) {
            return null;
        }
        return turnMapper.selectById(turnId);
    }

    /**
     * 删除指定会话中 {@code id >= fromMessageId} 的消息，并同步刷新 {@code chat_conversation.message_count}。
     *
     * @param conv          目标会话 DTO
     * @param fromMessageId 起始删除消息 ID（包含）
     */
    public void rewindMessagesFrom(ConversationDTO conv, Long fromMessageId) {
        messageMapper.delete(new LambdaQueryWrapper<ChatMessagePO>()
                .eq(ChatMessagePO::getConversationId, conv.getId())
                .ge(ChatMessagePO::getId, fromMessageId));

        Long remainingObj = messageMapper.selectCount(new LambdaQueryWrapper<ChatMessagePO>()
                .eq(ChatMessagePO::getConversationId, conv.getId()));
        int remaining = remainingObj != null ? remainingObj.intValue() : 0;
        OffsetDateTime now = OffsetDateTime.now();
        conversationMapper.update(
                null,
                new LambdaUpdateWrapper<ChatConversationPO>()
                        .eq(ChatConversationPO::getId, conv.getId())
                        .set(ChatConversationPO::getMessageCount, remaining)
                        .set(ChatConversationPO::getUpdatedAt, now));
        conv.setMessageCount(remaining);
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

    public static String resolveUpdatedTitle(String currentTitle, String content) {
        if (currentTitle != null && !currentTitle.isBlank()
                && !ChatConstant.DEFAULT_CONVERSATION_TITLE.equals(currentTitle)) {
            return currentTitle;
        }
        String raw = content != null ? content.trim() : "";
        String cleaned = LEADING_SPEAKER_PREFIX_PATTERN.matcher(raw).replaceFirst("").trim();
        String snippet = cleaned.replaceAll("\\s+", " ");
        if (snippet.isEmpty()) {
            return ChatConstant.DEFAULT_CONVERSATION_TITLE;
        }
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
