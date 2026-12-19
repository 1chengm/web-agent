package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.mapper.ChannelTaskEventMapper;
import com.mcc.webagent.mapper.ChannelTaskMapper;
import com.mcc.webagent.model.param.ChannelTaskCreateParam;
import com.mcc.webagent.model.param.ChannelTaskEventCreateParam;
import com.mcc.webagent.model.param.ChannelTaskQueryParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * IM 窗口轻量任务账本（{@code channel_task} + {@code channel_task_event}）聚合 Manager：
 * 统一通过 {@link #buildTaskQueryWrapper}、{@link #buildTaskUpdateWhereWrapper} 与 {@link #buildEventQueryWrapper}
 * 收敛全部 MyBatis-Plus 条件拼装，配合实体 patch 自动忽略 {@code null} 字段更新，严格遵守单向分层与开闭原则。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChannelTaskManager {

    private static final int MAX_SEQ_RETRY_ATTEMPTS = 3;
    private static final int DEFAULT_TASK_LIST_LIMIT = 5;
    private static final int MAX_TASK_LIST_LIMIT = 50;
    private static final int DEFAULT_WINDOW_EVENT_LIMIT = 8;
    private static final int MAX_EVENT_LIMIT = 30;
    private static final int MAX_TITLE_LENGTH = 200;
    private static final int MAX_CREATOR_LABEL_LENGTH = 64;
    private static final int MAX_EVENT_SUMMARY_LENGTH = 240;
    private static final String DEFAULT_TASK_TITLE = "未命名任务";

    private final ChannelTaskMapper taskMapper;
    private final ChannelTaskEventMapper eventMapper;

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
     * 按统一查询参数检索任务卡列表。
     */
    public List<ChannelTaskPO> listTasks(ChannelTaskQueryParam query) {
        if (query == null) {
            return Collections.emptyList();
        }
        List<ChannelTaskPO> rows = taskMapper.selectList(buildTaskQueryWrapper(query));
        return rows != null ? rows : Collections.emptyList();
    }

    /**
     * 查询指定窗口下近期未归档的任务卡列表（按 {@code updated_at DESC, id DESC} 排序）。
     */
    public List<ChannelTaskPO> listRecentActiveTasks(ChannelTaskWindowParam window, int limit) {
        if (!isValidWindow(window)) {
            return Collections.emptyList();
        }
        int safeLimit = limit <= 0 ? DEFAULT_TASK_LIST_LIMIT : Math.min(limit, MAX_TASK_LIST_LIMIT);
        return listTasks(ChannelTaskQueryParam.builder()
                .window(window)
                .archived(Boolean.FALSE)
                .orderByUpdatedDesc(true)
                .limit(safeLimit)
                .build());
    }

    /**
     * 按聊天窗口与短编号 {@code #taskSeq} 精准查询未归档的任务卡。
     */
    public ChannelTaskPO findByWindowAndSeq(ChannelTaskWindowParam window, int taskSeq) {
        if (!isValidWindow(window) || taskSeq <= 0) {
            return null;
        }
        return taskMapper.selectOne(buildTaskQueryWrapper(ChannelTaskQueryParam.builder()
                .window(window)
                .taskSeq(taskSeq)
                .archived(Boolean.FALSE)
                .build()));
    }

    /**
     * 按分支会话 ID 精准反查任务卡记录。
     */
    public ChannelTaskPO findByConversationId(Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            return null;
        }
        return taskMapper.selectOne(buildTaskQueryWrapper(ChannelTaskQueryParam.builder()
                .conversationId(conversationId)
                .build()));
    }

    /**
     * 统一局部更新任务卡：依托 MyBatis-Plus 默认 {@code FieldStrategy.NOT_NULL} 自动跳过 {@code null} 属性，
     * 同时统一防无 WHERE 条件全表更新。
     */
    public int updateTaskProgress(ChannelTaskUpdateParam param) {
        if (param == null) {
            return 0;
        }
        LambdaUpdateWrapper<ChannelTaskPO> where = buildTaskUpdateWhereWrapper(param);
        if (where.isEmptyOfWhere()) {
            return 0;
        }
        ChannelTaskPO patch = BeanCopyUtils.copy(param, ChannelTaskPO::new);
        patch.setId(null);
        patch.setConversationId(null);
        patch.setStatus(StringUtils.hasText(param.getStatus()) ? param.getStatus().trim() : null);
        patch.setTitle(StringUtils.hasText(param.getTitle()) ? truncate(param.getTitle().trim(), MAX_TITLE_LENGTH) : null);
        patch.setUpdatedAt(OffsetDateTime.now());
        return taskMapper.update(patch, where);
    }

    /**
     * 聚合回填分支任务里程碑并同步写入控制面活动事件（复用 {@link ChannelTaskUpdateParam}，异常静默兜底绝不中断 IM 交付）。
     */
    public void recordMilestone(ChannelTaskPO task, ChannelTaskUpdateParam param) {
        if (param == null) {
            return;
        }
        try {
            ChannelTaskPO targetTask = task != null
                    ? task
                    : (param.getConversationId() != null ? findByConversationId(param.getConversationId()) : null);
            if (targetTask == null || targetTask.getId() == null) {
                return;
            }
            param.setTaskId(targetTask.getId());
            updateTaskProgress(param);
            if (param.getEventType() != null && StringUtils.hasText(param.getLatestSummary())) {
                insertEventForTask(targetTask, param.getEventType(), null, param.getLatestSummary());
            }
        } catch (Exception e) {
            log.warn("更新分支任务里程碑失败（已捕获不中断 IM 交付）：branchConvId={}, error={}",
                    param.getConversationId(), e.getMessage());
        }
    }

    /**
     * 将指定窗口下所有未归档任务卡批量置为 {@code archived = true}（复用统一 {@link #updateTaskProgress}）。
     */
    public void archiveWindowTasks(ChannelTaskWindowParam window) {
        if (!isValidWindow(window)) {
            return;
        }
        updateTaskProgress(ChannelTaskUpdateParam.builder()
                .matchWindow(window)
                .matchArchived(Boolean.FALSE)
                .archived(Boolean.TRUE)
                .build());
    }

    /**
     * 启动自愈：将进程重启前滞留 {@code RUNNING} 的未归档任务卡收敛为 {@code FAILED} 并补记一条失败事件。
     */
    public int reconcileOrphanRunningTasks() {
        List<ChannelTaskPO> runningTasks = listTasks(ChannelTaskQueryParam.builder()
                .status(ChannelTaskStatusEnum.RUNNING.getCode())
                .archived(Boolean.FALSE)
                .build());
        if (runningTasks.isEmpty()) {
            return 0;
        }
        for (ChannelTaskPO task : runningTasks) {
            updateTaskProgress(ChannelTaskUpdateParam.builder()
                    .taskId(task.getId())
                    .matchStatus(ChannelTaskStatusEnum.RUNNING.getCode())
                    .status(ChannelTaskStatusEnum.FAILED.getCode())
                    .latestSummary("服务重启导致任务中断，请重新发起或继续指令")
                    .build());
            insertEventForTask(task, ChannelTaskEventTypeEnum.FAILED, "system", "服务重启中断，已自动收敛为失败态");
        }
        return runningTasks.size();
    }

    /**
     * 写入一条只追加的任务控制面活动事件；异常内部捕获打告警，确保绝不阻断 IM 主流程或交付回调。
     */
    public void insertEvent(ChannelTaskEventCreateParam param) {
        if (param == null || !param.isValid()) {
            return;
        }
        try {
            ChannelTaskEventPO po = BeanCopyUtils.copy(param, ChannelTaskEventPO::new);
            po.setChannelType(param.getChannelType().trim());
            po.setAppId(normalizeKeyPart(param.getAppId()));
            po.setChatScope(param.getChatScope().trim());
            po.setExternalChatId(param.getExternalChatId().trim());
            po.setMode(normalizeKeyPart(param.getMode()));
            po.setEventType(param.getEventType().getCode());
            po.setActorLabel(truncateWithEllipsis(normalizeSingleLine(param.getActorLabel()), MAX_CREATOR_LABEL_LENGTH));
            po.setSummary(truncateWithEllipsis(normalizeSingleLine(param.getSummary()), MAX_EVENT_SUMMARY_LENGTH));
            eventMapper.insert(po);
        } catch (Exception e) {
            log.warn("写入 channel_task_event 失败（已忽略不影响主流程）：taskId={}, seq={}, type={}, err={}",
                    param.getTaskId(), param.getTaskSeq(), param.getEventType(), e.getMessage());
        }
    }

    /**
     * 便捷方法：直接基于既有 {@link ChannelTaskPO} 构造并写入一条任务控制面事件。
     */
    public void insertEventForTask(
            ChannelTaskPO task,
            ChannelTaskEventTypeEnum eventType,
            String actorLabel,
            String summary) {
        if (task == null || task.getId() == null || task.getTaskSeq() == null || eventType == null) {
            return;
        }
        insertEvent(ChannelTaskEventCreateParam.builder()
                .channelType(task.getChannelType())
                .appId(task.getAppId())
                .chatScope(task.getChatScope())
                .externalChatId(task.getExternalChatId())
                .taskId(task.getId())
                .taskSeq(task.getTaskSeq())
                .mode(task.getMode())
                .eventType(eventType)
                .actorLabel(actorLabel)
                .summary(summary)
                .build());
    }

    /**
     * 查询当前聊天窗口下近期跨分支活动时间线（按时间正序返回，仅保留未归档任务事件）。
     */
    public List<ChannelTaskEventPO> listRecentWindowEvents(
            ChannelTaskWindowParam window,
            List<Long> activeTaskIds,
            int limit) {
        if (!isValidWindow(window) || CollectionUtils.isEmpty(activeTaskIds)) {
            return Collections.emptyList();
        }
        int safeLimit = limit <= 0 ? DEFAULT_WINDOW_EVENT_LIMIT : Math.min(limit, MAX_EVENT_LIMIT);
        return reverseChronological(eventMapper.selectList(
                buildEventQueryWrapper(window, null, activeTaskIds, safeLimit)));
    }

    /**
     * 查询指定任务卡的近期事件轨迹（按时间正序返回，供 L2 只读观测工具消费）。
     */
    public List<ChannelTaskEventPO> listRecentTaskEvents(Long taskId, int limit) {
        if (taskId == null || taskId <= 0L) {
            return Collections.emptyList();
        }
        int safeLimit = limit <= 0 ? DEFAULT_WINDOW_EVENT_LIMIT : Math.min(limit, MAX_EVENT_LIMIT);
        return reverseChronological(eventMapper.selectList(
                buildEventQueryWrapper(null, taskId, null, safeLimit)));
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
     * 在近期活跃任务列表中检索最近一条指定模式的任务卡。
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

    // ======================== 统一 Query / Update Wrapper 构建器 ========================

    private LambdaQueryWrapper<ChannelTaskPO> buildTaskQueryWrapper(ChannelTaskQueryParam q) {
        ChannelTaskWindowParam w = q.getWindow();
        boolean validWin = isValidWindow(w);
        return Wrappers.<ChannelTaskPO>lambdaQuery()
                .eq(validWin, ChannelTaskPO::getChannelType, validWin ? w.getChannelType() : null)
                .eq(validWin, ChannelTaskPO::getAppId, validWin ? normalizeKeyPart(w.getAppId()) : null)
                .eq(validWin, ChannelTaskPO::getChatScope, validWin ? w.getChatScope() : null)
                .eq(validWin, ChannelTaskPO::getExternalChatId, validWin ? w.getExternalChatId() : null)
                .eq(q.getTaskSeq() != null, ChannelTaskPO::getTaskSeq, q.getTaskSeq())
                .eq(q.getConversationId() != null, ChannelTaskPO::getConversationId, q.getConversationId())
                .eq(q.getArchived() != null, ChannelTaskPO::getArchived, q.getArchived())
                .eq(StringUtils.hasText(q.getStatus()), ChannelTaskPO::getStatus, q.getStatus())
                .orderByDesc(q.isOrderByTaskSeqDesc(), ChannelTaskPO::getTaskSeq)
                .orderByDesc(q.isOrderByUpdatedDesc(), ChannelTaskPO::getUpdatedAt, ChannelTaskPO::getId)
                .last(q.getLimit() != null && q.getLimit() > 0, "LIMIT " + q.getLimit());
    }

    private LambdaUpdateWrapper<ChannelTaskPO> buildTaskUpdateWhereWrapper(ChannelTaskUpdateParam u) {
        ChannelTaskWindowParam w = u.getMatchWindow();
        boolean validWin = isValidWindow(w);
        return Wrappers.<ChannelTaskPO>lambdaUpdate()
                .eq(u.getTaskId() != null && u.getTaskId() > 0L, ChannelTaskPO::getId, u.getTaskId())
                .eq(validWin, ChannelTaskPO::getChannelType, validWin ? w.getChannelType() : null)
                .eq(validWin, ChannelTaskPO::getAppId, validWin ? normalizeKeyPart(w.getAppId()) : null)
                .eq(validWin, ChannelTaskPO::getChatScope, validWin ? w.getChatScope() : null)
                .eq(validWin, ChannelTaskPO::getExternalChatId, validWin ? w.getExternalChatId() : null)
                .eq(u.getMatchArchived() != null, ChannelTaskPO::getArchived, u.getMatchArchived())
                .eq(StringUtils.hasText(u.getMatchStatus()), ChannelTaskPO::getStatus, u.getMatchStatus());
    }

    private LambdaQueryWrapper<ChannelTaskEventPO> buildEventQueryWrapper(
            ChannelTaskWindowParam w, Long taskId, List<Long> taskIds, int limit) {
        boolean validWin = isValidWindow(w);
        return Wrappers.<ChannelTaskEventPO>lambdaQuery()
                .eq(validWin, ChannelTaskEventPO::getChannelType, validWin ? w.getChannelType().trim() : null)
                .eq(validWin, ChannelTaskEventPO::getAppId, validWin ? normalizeKeyPart(w.getAppId()) : null)
                .eq(validWin, ChannelTaskEventPO::getChatScope, validWin ? w.getChatScope().trim() : null)
                .eq(validWin, ChannelTaskEventPO::getExternalChatId, validWin ? w.getExternalChatId().trim() : null)
                .eq(taskId != null, ChannelTaskEventPO::getTaskId, taskId)
                .in(!CollectionUtils.isEmpty(taskIds), ChannelTaskEventPO::getTaskId, taskIds)
                .orderByDesc(ChannelTaskEventPO::getCreatedAt, ChannelTaskEventPO::getId)
                .last(limit > 0, "LIMIT " + limit);
    }

    private int findMaxTaskSeq(ChannelTaskWindowParam window) {
        List<ChannelTaskPO> latest = taskMapper.selectList(
                buildTaskQueryWrapper(ChannelTaskQueryParam.builder()
                        .window(window)
                        .orderByTaskSeqDesc(true)
                        .limit(1)
                        .build()).select(ChannelTaskPO::getTaskSeq));
        if (latest == null || latest.isEmpty() || latest.get(0) == null || latest.get(0).getTaskSeq() == null) {
            return 0;
        }
        return latest.get(0).getTaskSeq();
    }

    private static List<ChannelTaskEventPO> reverseChronological(List<ChannelTaskEventPO> rows) {
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        List<ChannelTaskEventPO> ordered = new ArrayList<>(rows);
        Collections.reverse(ordered);
        return ordered;
    }

    private static String normalizeSingleLine(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String truncateWithEllipsis(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) {
            return text == null ? "" : text;
        }
        return text.substring(0, Math.max(1, maxLen - 1)) + "…";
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
