package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.mapper.ChannelTaskMapper;
import com.mcc.webagent.model.param.ChannelTaskCreateParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;

/**
 * IM 窗口轻量任务账本（{@code channel_task}）数据聚合 Manager：
 * 负责窗口内自增短编号 {@code task_seq} 分配（并发唯一键冲突自动重试）、近期活跃任务检索、
 * 里程碑进度回填及批量归档，严格遵守单向分层（严禁依赖 Service）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class ChannelTaskManager {

    private static final int MAX_SEQ_RETRY_ATTEMPTS = 3;
    private static final int DEFAULT_TASK_LIST_LIMIT = 5;
    private static final int MAX_TASK_LIST_LIMIT = 50;
    private static final int MAX_TITLE_LENGTH = 200;
    private static final int MAX_CREATOR_LABEL_LENGTH = 64;
    private static final String DEFAULT_TASK_TITLE = "未命名任务";

    private final ChannelTaskMapper taskMapper;

    /**
     * 在指定聊天窗口下创建新任务卡，自动分配递增 {@code task_seq}（并发唯一键冲突时重新查询并最多重试 3 次）。
     */
    public ChannelTaskPO insertTask(ChannelTaskCreateParam param) {
        if (param == null
                || !StringUtils.hasText(param.getChannelType())
                || !StringUtils.hasText(param.getChatScope())
                || !StringUtils.hasText(param.getExternalChatId())
                || param.getOwnerUserId() == null
                || !StringUtils.hasText(param.getMode())
                || param.getConversationId() == null) {
            throw new IllegalArgumentException("创建 channel_task 必填参数缺失");
        }

        ChannelTaskWindowParam window = ChannelTaskWindowParam.of(
                param.getChannelType().trim(),
                param.getAppId(),
                param.getChatScope().trim(),
                param.getExternalChatId().trim());

        DuplicateKeyException lastConflict = null;
        for (int attempt = 0; attempt < MAX_SEQ_RETRY_ATTEMPTS; attempt++) {
            int nextSeq = findMaxTaskSeq(window) + 1;
            OffsetDateTime now = OffsetDateTime.now();

            ChannelTaskPO po = BeanCopyUtils.copy(param, ChannelTaskPO::new);
            po.setChannelType(window.getChannelType());
            po.setAppId(window.getAppId());
            po.setChatScope(window.getChatScope());
            po.setExternalChatId(window.getExternalChatId());
            po.setTaskSeq(nextSeq);
            po.setCreatorExternalUid(normalizeKeyPart(param.getCreatorExternalUid()));
            po.setCreatorLabel(truncate(normalizeKeyPart(param.getCreatorLabel()), MAX_CREATOR_LABEL_LENGTH));
            po.setTitle(normalizeTitle(param.getTitle()));
            po.setStatus(StringUtils.hasText(param.getStatus())
                    ? param.getStatus().trim()
                    : ChannelTaskStatusEnum.RUNNING.getCode());
            po.setArchived(Boolean.FALSE);
            po.setCreatedAt(now);
            po.setUpdatedAt(now);

            try {
                taskMapper.insert(po);
                return po;
            } catch (DuplicateKeyException e) {
                lastConflict = e;
            }
        }
        throw lastConflict != null
                ? lastConflict
                : new DuplicateKeyException("分配窗口任务编号 task_seq 失败");
    }

    /**
     * 查询指定窗口下近期未归档的任务卡列表（按 {@code updated_at DESC, id DESC} 排序）。
     */
    public List<ChannelTaskPO> listRecentActiveTasks(ChannelTaskWindowParam window, int limit) {
        if (!isValidWindow(window)) {
            return Collections.emptyList();
        }
        int safeLimit = limit <= 0 ? DEFAULT_TASK_LIST_LIMIT : Math.min(limit, MAX_TASK_LIST_LIMIT);
        List<ChannelTaskPO> rows = taskMapper.selectList(
                new LambdaQueryWrapper<ChannelTaskPO>()
                        .eq(ChannelTaskPO::getChannelType, window.getChannelType())
                        .eq(ChannelTaskPO::getAppId, normalizeKeyPart(window.getAppId()))
                        .eq(ChannelTaskPO::getChatScope, window.getChatScope())
                        .eq(ChannelTaskPO::getExternalChatId, window.getExternalChatId())
                        .eq(ChannelTaskPO::getArchived, Boolean.FALSE)
                        .orderByDesc(ChannelTaskPO::getUpdatedAt)
                        .orderByDesc(ChannelTaskPO::getId)
                        .last("LIMIT " + safeLimit));
        return rows != null ? rows : Collections.emptyList();
    }

    /**
     * 按聊天窗口与短编号 {@code #taskSeq} 精准查询未归档的任务卡。
     */
    public ChannelTaskPO findByWindowAndSeq(ChannelTaskWindowParam window, int taskSeq) {
        if (!isValidWindow(window) || taskSeq <= 0) {
            return null;
        }
        return taskMapper.selectOne(new LambdaQueryWrapper<ChannelTaskPO>()
                .eq(ChannelTaskPO::getChannelType, window.getChannelType())
                .eq(ChannelTaskPO::getAppId, normalizeKeyPart(window.getAppId()))
                .eq(ChannelTaskPO::getChatScope, window.getChatScope())
                .eq(ChannelTaskPO::getExternalChatId, window.getExternalChatId())
                .eq(ChannelTaskPO::getTaskSeq, taskSeq)
                .eq(ChannelTaskPO::getArchived, Boolean.FALSE));
    }

    /**
     * 按分支会话 ID 精准反查任务卡记录。
     */
    public ChannelTaskPO findByConversationId(Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            return null;
        }
        return taskMapper.selectOne(new LambdaQueryWrapper<ChannelTaskPO>()
                .eq(ChannelTaskPO::getConversationId, conversationId));
    }

    /**
     * 局部更新任务卡进度（仅更新非空字段，并显式刷新 {@code updatedAt}）。
     */
    public void updateTaskProgress(ChannelTaskUpdateParam param) {
        if (param == null || param.getTaskId() == null || param.getTaskId() <= 0L) {
            return;
        }
        LambdaUpdateWrapper<ChannelTaskPO> wrapper = new LambdaUpdateWrapper<ChannelTaskPO>()
                .eq(ChannelTaskPO::getId, param.getTaskId())
                .set(ChannelTaskPO::getUpdatedAt, OffsetDateTime.now());
        if (StringUtils.hasText(param.getStatus())) {
            wrapper.set(ChannelTaskPO::getStatus, param.getStatus().trim());
        }
        if (StringUtils.hasText(param.getTitle())) {
            wrapper.set(ChannelTaskPO::getTitle, truncate(param.getTitle().trim(), MAX_TITLE_LENGTH));
        }
        if (param.getLatestSummary() != null) {
            wrapper.set(ChannelTaskPO::getLatestSummary, param.getLatestSummary());
        }
        if (param.getPublicUrl() != null) {
            wrapper.set(ChannelTaskPO::getPublicUrl, param.getPublicUrl());
        }
        if (param.getLastTrunkMsgId() != null) {
            wrapper.set(ChannelTaskPO::getLastTrunkMsgId, param.getLastTrunkMsgId());
        }
        if (param.getArchived() != null) {
            wrapper.set(ChannelTaskPO::getArchived, param.getArchived());
        }
        taskMapper.update(null, wrapper);
    }

    /**
     * 将指定窗口下所有未归档任务卡批量置为 {@code archived = true}（用于 {@code /new} 重置及 DM 解绑/换绑隔离）。
     */
    public void archiveWindowTasks(ChannelTaskWindowParam window) {
        if (!isValidWindow(window)) {
            return;
        }
        taskMapper.update(null, new LambdaUpdateWrapper<ChannelTaskPO>()
                .eq(ChannelTaskPO::getChannelType, window.getChannelType())
                .eq(ChannelTaskPO::getAppId, normalizeKeyPart(window.getAppId()))
                .eq(ChannelTaskPO::getChatScope, window.getChatScope())
                .eq(ChannelTaskPO::getExternalChatId, window.getExternalChatId())
                .eq(ChannelTaskPO::getArchived, Boolean.FALSE)
                .set(ChannelTaskPO::getArchived, Boolean.TRUE)
                .set(ChannelTaskPO::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 在近期活跃任务列表中定位唯一处于 {@code OUTLINE_DRAFT} 且未超过粘性时间窗口的 PPT 任务（超过 1 个时返回 {@code null} 防歧义）。
     */
    public static ChannelTaskPO findUniqueRecentOutlineDraftTask(List<ChannelTaskPO> recentTasks, int stickyMinutes) {
        if (recentTasks == null || recentTasks.isEmpty()) {
            return null;
        }
        OffsetDateTime cutoff = OffsetDateTime.now().minusMinutes(Math.max(1, stickyMinutes));
        ChannelTaskPO match = null;
        for (ChannelTaskPO task : recentTasks) {
            if (task == null || Boolean.TRUE.equals(task.getArchived())) {
                continue;
            }
            if (!AgentModeEnum.PPT.matches(task.getMode())
                    || !ChannelTaskStatusEnum.OUTLINE_DRAFT.matches(task.getStatus())) {
                continue;
            }
            if (task.getUpdatedAt() != null && task.getUpdatedAt().isBefore(cutoff)) {
                continue;
            }
            if (match != null) {
                return null;
            }
            match = task;
        }
        return match;
    }

    /**
     * 判断近期活跃任务中是否存在尚未确认的 PPT 大纲草稿。
     */
    public static boolean hasAnyOutlineDraft(List<ChannelTaskPO> recentTasks) {
        if (recentTasks == null) {
            return false;
        }
        for (ChannelTaskPO task : recentTasks) {
            if (task != null && !Boolean.TRUE.equals(task.getArchived())
                    && AgentModeEnum.PPT.matches(task.getMode())
                    && ChannelTaskStatusEnum.OUTLINE_DRAFT.matches(task.getStatus())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 在近期活跃任务列表中检索最近一条指定模式（如 {@code WEB_APP}）的任务卡。
     */
    public static ChannelTaskPO findLatestTaskByMode(List<ChannelTaskPO> recentTasks, AgentModeEnum mode) {
        if (recentTasks == null || recentTasks.isEmpty() || mode == null) {
            return null;
        }
        for (ChannelTaskPO task : recentTasks) {
            if (task != null && !Boolean.TRUE.equals(task.getArchived()) && mode.matches(task.getMode())) {
                return task;
            }
        }
        return null;
    }

    private int findMaxTaskSeq(ChannelTaskWindowParam window) {
        List<ChannelTaskPO> latest = taskMapper.selectList(
                new LambdaQueryWrapper<ChannelTaskPO>()
                        .select(ChannelTaskPO::getTaskSeq)
                        .eq(ChannelTaskPO::getChannelType, window.getChannelType())
                        .eq(ChannelTaskPO::getAppId, normalizeKeyPart(window.getAppId()))
                        .eq(ChannelTaskPO::getChatScope, window.getChatScope())
                        .eq(ChannelTaskPO::getExternalChatId, window.getExternalChatId())
                        .orderByDesc(ChannelTaskPO::getTaskSeq)
                        .last("LIMIT 1"));
        if (latest == null || latest.isEmpty() || latest.get(0) == null || latest.get(0).getTaskSeq() == null) {
            return 0;
        }
        return latest.get(0).getTaskSeq();
    }

    private static boolean isValidWindow(ChannelTaskWindowParam window) {
        return window != null
                && StringUtils.hasText(window.getChannelType())
                && StringUtils.hasText(window.getChatScope())
                && StringUtils.hasText(window.getExternalChatId());
    }

    private static String normalizeKeyPart(String raw) {
        return raw != null ? raw.trim() : "";
    }

    private static String normalizeTitle(String rawTitle) {
        if (!StringUtils.hasText(rawTitle)) {
            return DEFAULT_TASK_TITLE;
        }
        return truncate(rawTitle.trim(), MAX_TITLE_LENGTH);
    }

    private static String truncate(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) {
            return text;
        }
        return text.substring(0, maxLen);
    }
}
