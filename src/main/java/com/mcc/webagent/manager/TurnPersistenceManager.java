package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.FinishReasonEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.MessageRoleEnum;
import com.mcc.webagent.common.enums.ToolCallStatusEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.mapper.ToolCallLogMapper;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.param.ArtifactUpdateParam;
import com.mcc.webagent.model.param.MessageDeltaQueryParam;
import com.mcc.webagent.model.param.TurnFinalizeParam;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.po.ToolCallLogPO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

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
@Slf4j
public class TurnPersistenceManager {

    private static final String RESTART_ERROR_CODE = "PROCESS_RESTART";
    private static final Pattern LEADING_SPEAKER_PREFIX_PATTERN = Pattern.compile("^\\[发言人:\\s*[^\\]]*]\\s*");

    private final ChatConversationMapper conversationMapper;
    private final ChatTurnMapper turnMapper;
    private final ChatMessageMapper messageMapper;
    private final ToolCallLogMapper toolCallLogMapper;
    private final ArtifactManager artifactManager;
    private final PptDeckManager pptDeckManager;
    private final ChannelTaskManager channelTaskManager;

    /**
     * 将进程重启前残留的 RUNNING 轮次标记为 ERROR，并分别委托 {@link PptDeckManager} 与 {@link ChannelTaskManager}
     * 完成各自领域的孤儿任务自愈（无返回值快捷入口，兼容既有测试）。
     */
    public void reconcileOrphanTurns() {
        reconcileOrphanTurnsReturning();
    }

    /**
     * 将进程重启前残留的 RUNNING 轮次收敛为 ERROR，并返回本次自愈的轮次清单供上层服务幂等释放预冻结配额。
     */
    public List<ChatTurnPO> reconcileOrphanTurnsReturning() {
        List<ChatTurnPO> orphanTurns = Collections.emptyList();
        try {
            List<ChatTurnPO> found = turnMapper.selectList(Wrappers.<ChatTurnPO>lambdaQuery()
                    .select(ChatTurnPO::getId, ChatTurnPO::getUserId)
                    .eq(ChatTurnPO::getStatus, TurnStatusEnum.RUNNING.getCode()));
            if (found != null && !found.isEmpty()) {
                orphanTurns = found;
            }
            ChatTurnPO patch = new ChatTurnPO();
            patch.setStatus(TurnStatusEnum.ERROR.getCode());
            patch.setErrorCode(RESTART_ERROR_CODE);
            patch.setFinishedAt(OffsetDateTime.now());
            int updated = turnMapper.update(patch, Wrappers.<ChatTurnPO>lambdaUpdate()
                    .eq(ChatTurnPO::getStatus, TurnStatusEnum.RUNNING.getCode()));
            if (updated > 0) {
                log.warn("已将 {} 个因进程重启而中断的轮次收敛为 ERROR", updated);
            }
        } catch (Exception e) {
            log.warn("启动自愈清理孤儿轮次失败：{}", e.getMessage());
        }
        try {
            int pptFixed = pptDeckManager.reconcileOrphanRunningDecks(RESTART_ERROR_CODE);
            if (pptFixed > 0) {
                log.warn("已将 {} 个因进程重启滞留 RUNNING 的 ppt_deck 完成状态自愈", pptFixed);
            }
        } catch (Exception e) {
            log.warn("启动自愈清理孤儿 ppt_deck 失败：{}", e.getMessage());
        }
        try {
            int taskFixed = channelTaskManager.reconcileOrphanRunningTasks();
            if (taskFixed > 0) {
                log.warn("已将 {} 个因进程重启滞留 RUNNING 的 channel_task 收敛为 FAILED", taskFixed);
            }
        } catch (Exception e) {
            log.warn("启动自愈清理孤儿 channel_task 失败：{}", e.getMessage());
        }
        return orphanTurns;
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
            ArtifactPO artifact = artifactManager.findById(artifactId);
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
                artifactManager.update(ArtifactUpdateParam.builder()
                        .id(artifactId)
                        .matchUserId(userId)
                        .matchConversationIdIsNull(true)
                        .conversationId(conversationId)
                        .build());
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
            ArtifactPO artifact = artifactManager.findById(id);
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
        Long count = turnMapper.selectCount(buildTurnQueryWrapper(
                conversationId, null, TurnStatusEnum.activeStatusCodes(), null));
        return count != null && count > 0L;
    }

    /**
     * 查询指定会话当前处于 {@code RUNNING} 状态的最新活跃轮次（无活跃轮次返回 {@code null}）。
     */
    public ChatTurnPO findActiveTurnByConversation(Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            return null;
        }
        List<ChatTurnPO> rows = turnMapper.selectList(buildTurnQueryWrapper(
                conversationId, TurnStatusEnum.RUNNING.getCode(), null, 1));
        return (rows == null || rows.isEmpty()) ? null : rows.get(0);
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
        turnPO.setCachedTokens(0);
        turnPO.setCacheCreationTokens(0);
        turnPO.setReasoningTokens(0);
        turnPO.setStepCount(0);
        turnPO.setRewound(Boolean.FALSE);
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
        ChatConversationPO convPatch = new ChatConversationPO();
        convPatch.setTitle(updatedTitle);
        convPatch.setLastMessageAt(now);
        convPatch.setMessageCount(nextCount);
        convPatch.setUpdatedAt(now);
        updateConversationById(conv.getId(), convPatch);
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
                Wrappers.<ChatConversationPO>lambdaQuery()
                        .select(ChatConversationPO::getId, ChatConversationPO::getMessageCount)
                        .eq(ChatConversationPO::getId, conversationId));
        int nextCount = (latestConv != null && latestConv.getMessageCount() != null
                ? latestConv.getMessageCount()
                : 0) + 1;
        ChatConversationPO convPatch = new ChatConversationPO();
        convPatch.setLastMessageAt(now);
        convPatch.setUpdatedAt(now);
        convPatch.setMessageCount(nextCount);
        updateConversationById(conversationId, convPatch);

        return assistantMsg.getId();
    }

    public void finalizeTurnRecord(TurnFinalizeParam param) {
        if (param == null || param.getTurnId() == null) {
            return;
        }
        ChatTurnPO patch = new ChatTurnPO();
        patch.setStatus(param.getFinalStatus().getCode());
        if (param.getModelId() != null && !param.getModelId().isBlank()) {
            patch.setModelId(param.getModelId().trim());
        }
        patch.setPromptTokens(param.getPromptTokens());
        patch.setCompletionTokens(param.getCompletionTokens());
        patch.setCachedTokens(param.getCachedTokens());
        patch.setCacheCreationTokens(param.getCacheCreationTokens());
        patch.setReasoningTokens(param.getReasoningTokens());
        patch.setStepCount(param.getStepCount());
        patch.setTelemetry(param.getTelemetry());
        patch.setElapsedMs(param.getElapsedMs());
        patch.setErrorCode(param.getErrorCode());
        patch.setAfterContextSize(param.getAfterContextSize());
        patch.setFinishedAt(OffsetDateTime.now());

        LambdaUpdateWrapper<ChatTurnPO> wrapper = Wrappers.<ChatTurnPO>lambdaUpdate()
                .eq(ChatTurnPO::getId, param.getTurnId())
                .set(param.getErrorCode() == null, ChatTurnPO::getErrorCode, null)
                .set(param.getTelemetry() == null, ChatTurnPO::getTelemetry, null, com.mcc.webagent.config.PgJsonbTypeHandler.MAPPING);
        turnMapper.update(patch, wrapper);
    }

    /**
     * 将指定会话中 {@code id >= fromTurnId} 的轮次标记为已回滚（{@code rewound = true}），
     * 供 {@code edit-last} 隔离上下文锚点同时保留每日账本消耗。
     */
    public void markTurnsRewoundFrom(Long conversationId, Long fromTurnId) {
        if (conversationId == null || conversationId <= 0L || fromTurnId == null || fromTurnId <= 0L) {
            return;
        }
        ChatTurnPO patch = new ChatTurnPO();
        patch.setRewound(Boolean.TRUE);
        turnMapper.update(patch, Wrappers.<ChatTurnPO>lambdaUpdate()
                .eq(ChatTurnPO::getConversationId, conversationId)
                .ge(ChatTurnPO::getId, fromTurnId));
    }

    public void updateTurnStopped(Long turnId) {
        ChatTurnPO patch = new ChatTurnPO();
        patch.setStatus(TurnStatusEnum.STOPPED.getCode());
        patch.setFinishedAt(OffsetDateTime.now());
        turnMapper.update(patch, Wrappers.<ChatTurnPO>lambdaUpdate()
                .eq(ChatTurnPO::getId, turnId)
                .in(ChatTurnPO::getStatus, TurnStatusEnum.activeStatusCodes()));
    }

    public void updateLastSeq(Long turnId, int lastSeq) {
        ChatTurnPO patch = new ChatTurnPO();
        patch.setLastSeq(lastSeq);
        turnMapper.update(patch, Wrappers.<ChatTurnPO>lambdaUpdate()
                .eq(ChatTurnPO::getId, turnId));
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
                buildMessageQueryWrapper(conversationId, MessageRoleEnum.USER.getCode(), null, null, null, false, 1));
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
                buildMessageQueryWrapper(conversationId, null, beforeMessageId, null, null, true, null));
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
                buildMessageQueryWrapper(conversationId, null, null, null, null, false, safeLimit));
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
                buildMessageQueryWrapper(param.getConversationId(), null, null, param.getAfterMessageId(), null, false, safeLimit));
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
                buildMessageQueryWrapper(conversationId, null, null, null, null, false, 1)
                        .select(ChatMessagePO::getId));
        if (rows == null || rows.isEmpty() || rows.get(0) == null || rows.get(0).getId() == null) {
            return 0L;
        }
        return rows.get(0).getId();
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
        messageMapper.delete(buildMessageQueryWrapper(conv.getId(), null, null, null, fromMessageId, null, null));

        Long remainingObj = messageMapper.selectCount(
                buildMessageQueryWrapper(conv.getId(), null, null, null, null, null, null));
        int remaining = remainingObj != null ? remainingObj.intValue() : 0;
        ChatConversationPO convPatch = new ChatConversationPO();
        convPatch.setMessageCount(remaining);
        convPatch.setUpdatedAt(OffsetDateTime.now());
        updateConversationById(conv.getId(), convPatch);
        conv.setMessageCount(remaining);
    }

    private LambdaQueryWrapper<ChatTurnPO> buildTurnQueryWrapper(
            Long conversationId, String status, List<String> statuses, Integer limit) {
        return Wrappers.<ChatTurnPO>lambdaQuery()
                .eq(conversationId != null, ChatTurnPO::getConversationId, conversationId)
                .eq(StringUtils.hasText(status), ChatTurnPO::getStatus, status)
                .in(!CollectionUtils.isEmpty(statuses), ChatTurnPO::getStatus, statuses)
                .orderByDesc(limit != null, ChatTurnPO::getId)
                .last(limit != null && limit > 0, "LIMIT " + limit);
    }

    private LambdaQueryWrapper<ChatMessagePO> buildMessageQueryWrapper(
            Long conversationId,
            String role,
            Long ltId,
            Long gtId,
            Long geId,
            Boolean orderByIdAsc,
            Integer limit) {
        return Wrappers.<ChatMessagePO>lambdaQuery()
                .eq(conversationId != null, ChatMessagePO::getConversationId, conversationId)
                .eq(StringUtils.hasText(role), ChatMessagePO::getRole, role)
                .lt(ltId != null, ChatMessagePO::getId, ltId)
                .gt(gtId != null, ChatMessagePO::getId, gtId)
                .ge(geId != null, ChatMessagePO::getId, geId)
                .orderBy(orderByIdAsc != null, Boolean.TRUE.equals(orderByIdAsc), ChatMessagePO::getId)
                .last(limit != null && limit > 0, "LIMIT " + limit);
    }

    private void updateConversationById(Long conversationId, ChatConversationPO patch) {
        conversationMapper.update(patch, Wrappers.<ChatConversationPO>lambdaUpdate()
                .eq(ChatConversationPO::getId, conversationId));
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
            log.warn("写入 tool_call_log 失败，turnId={}, tool={}, error={}", turn.getId(), toolName, e.getMessage());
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
