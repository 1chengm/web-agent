package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.mapper.ChannelTaskEventMapper;
import com.mcc.webagent.model.param.ChannelTaskEventCreateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * IM 分支任务控制面活动事件（{@code channel_task_event}）数据聚合 Manager：
 * 提供只追加事件落盘、窗口跨分支近期活动时间线查询与单任务事件轨迹查询，严格遵守单向分层。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChannelTaskEventManager {

    private static final int DEFAULT_WINDOW_EVENT_LIMIT = 8;
    private static final int MAX_EVENT_LIMIT = 30;
    private static final int MAX_SUMMARY_LENGTH = 240;
    private static final int MAX_ACTOR_LABEL_LENGTH = 64;

    private final ChannelTaskEventMapper eventMapper;

    /**
     * 写入一条只追加的任务控制面活动事件；异常内部捕获打告警，确保绝不阻断 IM 主流程或交付回调。
     */
    public void insertEvent(ChannelTaskEventCreateParam param) {
        if (param == null
                || !StringUtils.hasText(param.getChannelType())
                || !StringUtils.hasText(param.getChatScope())
                || !StringUtils.hasText(param.getExternalChatId())
                || param.getTaskId() == null
                || param.getTaskSeq() == null
                || param.getEventType() == null
                || !StringUtils.hasText(param.getSummary())) {
            return;
        }
        try {
            ChannelTaskEventPO po = BeanCopyUtils.copy(param, ChannelTaskEventPO::new);
            po.setChannelType(param.getChannelType().trim());
            po.setAppId(param.getAppId() != null ? param.getAppId().trim() : "");
            po.setChatScope(param.getChatScope().trim());
            po.setExternalChatId(param.getExternalChatId().trim());
            po.setMode(param.getMode() != null ? param.getMode().trim() : "");
            po.setEventType(param.getEventType().getCode());
            po.setActorLabel(truncate(normalizeSingleLine(param.getActorLabel()), MAX_ACTOR_LABEL_LENGTH));
            po.setSummary(truncate(normalizeSingleLine(param.getSummary()), MAX_SUMMARY_LENGTH));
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
        if (window == null
                || !StringUtils.hasText(window.getChannelType())
                || !StringUtils.hasText(window.getChatScope())
                || !StringUtils.hasText(window.getExternalChatId())
                || activeTaskIds == null
                || activeTaskIds.isEmpty()) {
            return Collections.emptyList();
        }
        int safeLimit = limit <= 0 ? DEFAULT_WINDOW_EVENT_LIMIT : Math.min(limit, MAX_EVENT_LIMIT);
        List<ChannelTaskEventPO> rows = eventMapper.selectList(
                new LambdaQueryWrapper<ChannelTaskEventPO>()
                        .eq(ChannelTaskEventPO::getChannelType, window.getChannelType().trim())
                        .eq(ChannelTaskEventPO::getAppId, window.getAppId() != null ? window.getAppId().trim() : "")
                        .eq(ChannelTaskEventPO::getChatScope, window.getChatScope().trim())
                        .eq(ChannelTaskEventPO::getExternalChatId, window.getExternalChatId().trim())
                        .in(ChannelTaskEventPO::getTaskId, activeTaskIds)
                        .orderByDesc(ChannelTaskEventPO::getCreatedAt)
                        .orderByDesc(ChannelTaskEventPO::getId)
                        .last("LIMIT " + safeLimit));
        return reverseChronological(rows);
    }

    /**
     * 查询指定任务卡的近期事件轨迹（按时间正序返回，供 L2 只读观测工具消费）。
     */
    public List<ChannelTaskEventPO> listRecentTaskEvents(Long taskId, int limit) {
        if (taskId == null || taskId <= 0L) {
            return Collections.emptyList();
        }
        int safeLimit = limit <= 0 ? DEFAULT_WINDOW_EVENT_LIMIT : Math.min(limit, MAX_EVENT_LIMIT);
        List<ChannelTaskEventPO> rows = eventMapper.selectList(
                new LambdaQueryWrapper<ChannelTaskEventPO>()
                        .eq(ChannelTaskEventPO::getTaskId, taskId)
                        .orderByDesc(ChannelTaskEventPO::getCreatedAt)
                        .orderByDesc(ChannelTaskEventPO::getId)
                        .last("LIMIT " + safeLimit));
        return reverseChronological(rows);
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

    private static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s == null ? "" : s;
        }
        return s.substring(0, Math.max(1, maxLen - 1)) + "…";
    }
}
