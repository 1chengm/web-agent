package com.mcc.webagent.service.impl;

import com.mcc.webagent.channel.util.ChannelReplySender;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.vo.PublishResultVO;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import com.mcc.webagent.strategy.channel.delivery.PptDeliveryStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * IM 分支任务操作协调器（包级协作者）：
 * 专注处理任务实时进度视图增强、分支会话存活性校验与归档自愈、以及 {@code /publish [#seq]} 网页发布编排；
 * 文案模板由 {@code ChannelReplyTemplates} 承接，终态交付由 {@code ChannelDeliveryExecutor} 策略路由承接。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ChannelTaskCoordinator {

    private final WebAgentProperties properties;
    private final PptDeckManager pptDeckManager;
    private final ConversationService conversationService;
    private final SiteService siteService;
    private final PublishService publishService;
    private final ChannelTaskManager channelTaskManager;

    /**
     * 为列表中处于 {@code RUNNING} 状态的 PPT 任务拼装实时阶段与配图完成进度（不修改原始 PO 对象）。
     */
    List<ChannelTaskPO> enrichTasksWithLiveProgress(List<ChannelTaskPO> recentTasks) {
        if (recentTasks == null || recentTasks.isEmpty()) {
            return Collections.emptyList();
        }
        List<ChannelTaskPO> enriched = new ArrayList<>(recentTasks.size());
        for (ChannelTaskPO task : recentTasks) {
            if (task == null
                    || !ChannelTaskStatusEnum.RUNNING.matches(task.getStatus())
                    || !AgentModeEnum.PPT.matches(task.getMode())) {
                enriched.add(task);
                continue;
            }
            String liveSummary = resolveLivePptSummary(task);
            if (!StringUtils.hasText(liveSummary)) {
                enriched.add(task);
                continue;
            }
            ChannelTaskPO copy = BeanCopyUtils.copy(task, ChannelTaskPO::new);
            String existingSummary = task.getLatestSummary() != null ? task.getLatestSummary().trim() : "";
            if (StringUtils.hasText(existingSummary) && !existingSummary.startsWith(liveSummary)) {
                copy.setLatestSummary(liveSummary + " ｜ " + existingSummary);
            } else {
                copy.setLatestSummary(liveSummary);
            }
            enriched.add(copy);
        }
        return enriched;
    }

    ChannelTaskPO findTaskBySeq(ChannelTaskWindowParam window, List<ChannelTaskPO> recentTasks, Integer taskSeq) {
        if (taskSeq == null || taskSeq <= 0) {
            return null;
        }
        if (recentTasks != null) {
            for (ChannelTaskPO task : recentTasks) {
                if (task != null && taskSeq.equals(task.getTaskSeq()) && !Boolean.TRUE.equals(task.getArchived())) {
                    return task;
                }
            }
        }
        return channelTaskManager.findByWindowAndSeq(window, taskSeq);
    }

    ConversationDTO findActiveBranchConversationOrArchive(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            Long ownerUserId,
            ChannelTaskPO task,
            String archivedReplyMsg) {
        try {
            return conversationService.findOwnedConversation(ownerUserId, task.getConversationId());
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.NOT_FOUND || be.getErrorCode() == ErrorCodeEnum.FORBIDDEN) {
                log.info("分支任务会话已在 Web 端被删除，自动归档任务卡：taskId={}, seq={}, convId={}",
                        task.getId(), task.getTaskSeq(), task.getConversationId());
                channelTaskManager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                        .taskId(task.getId())
                        .archived(Boolean.TRUE)
                        .build());
                ChannelReplySender.safeReplyText(adapter, inbound, archivedReplyMsg);
                return null;
            }
            throw be;
        }
    }

    void handlePublishWebAppCommand(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            ChannelTaskWindowParam window,
            boolean isGroup,
            Long ownerUserId,
            List<ChannelTaskPO> recentTasks,
            Integer explicitSeq,
            String rawArg) {
        if (explicitSeq == null && StringUtils.hasText(rawArg)) {
            ChannelReplySender.safeReplyText(adapter, inbound,
                    "参数格式有误，请发送 /publish（发布最近一个网页应用）或 /publish #编号。");
            return;
        }

        if (explicitSeq != null) {
            ChannelTaskPO explicitTask = findTaskBySeq(window, recentTasks, explicitSeq);
            if (explicitTask == null || !AgentModeEnum.TASK.matches(explicitTask.getMode())) {
                ChannelReplySender.safeReplyText(adapter, inbound,
                        "未找到编号为 #" + explicitSeq + " 的可发布网页应用任务，请发送 /tasks 查看任务列表。");
                return;
            }
            publishWebAppTask(adapter, inbound, isGroup, ownerUserId, explicitTask);
            return;
        }

        ChannelTaskPO latestPublishable = findLatestPublishableTask(recentTasks);
        if (latestPublishable != null) {
            publishWebAppTask(adapter, inbound, isGroup, ownerUserId, latestPublishable);
            return;
        }

        ChannelReplySender.safeReplyText(adapter, inbound,
                "当前聊天窗口暂无可发布的网页应用任务，请先发送 /task <需求> 构建网页应用，或发送 /tasks 查看任务列表。");
    }

    private ChannelTaskPO findLatestPublishableTask(List<ChannelTaskPO> recentTasks) {
        if (recentTasks == null || recentTasks.isEmpty()) {
            return null;
        }
        for (ChannelTaskPO task : recentTasks) {
            if (task == null || Boolean.TRUE.equals(task.getArchived())
                    || !AgentModeEnum.TASK.matches(task.getMode())
                    || task.getConversationId() == null) {
                continue;
            }
            SiteDTO site = siteService.findByConversationId(task.getConversationId());
            if (site != null && site.getId() != null && site.getPreviewVersion() != null) {
                return task;
            }
        }
        return null;
    }

    void publishWebAppTask(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            boolean isGroup,
            Long ownerUserId,
            ChannelTaskPO task) {
        ConversationDTO branchConv = findActiveBranchConversationOrArchive(
                adapter, inbound, ownerUserId, task,
                "任务 #" + task.getTaskSeq() + " 关联的网页应用会话已在工作台被删除，已自动归档。");
        if (branchConv == null) {
            return;
        }

        SiteDTO site = siteService.findByConversationId(branchConv.getId());
        if (site == null || site.getId() == null) {
            ChannelReplySender.safeReplyText(adapter, inbound, "未找到该任务关联的网页应用，请确认应用已完成构建。");
            return;
        }

        try {
            PublishResultVO published = publishService.publish(new SiteVersionParam(ownerUserId, site.getId(), null));
            String publicBaseUrl = properties.getChannel().resolvePublicBaseUrl();
            String fullPublishUrl = toAbsolutePublicUrl(publicBaseUrl, published.getPublishUrl());
            Integer liveVersion = published.getCurrentVersion();
            String seqPrefix = (task.getTaskSeq() != null) ? ("【任务 #" + task.getTaskSeq() + "】") : "";

            if (isGroup) {
                ChannelReplySender.safeReplyText(adapter, inbound,
                        seqPrefix + "网页应用 v" + liveVersion + " 已正式发布！全群可直接免登访问：\n"
                                + "公开访问链接：" + fullPublishUrl);
            } else {
                String workbenchUrl = publicBaseUrl + "/c/" + branchConv.getId();
                ChannelReplySender.safeReplyText(adapter, inbound,
                        seqPrefix + "网页应用 v" + liveVersion + " 已正式发布！\n"
                                + "公开访问链接：" + fullPublishUrl + "\n"
                                + "工作台管理与回滚：" + workbenchUrl);
            }

            String summary = "网页应用 v" + liveVersion + " 已正式发布";
            channelTaskManager.recordMilestone(task, ChannelTaskUpdateParam.builder()
                    .conversationId(branchConv.getId())
                    .status(ChannelTaskStatusEnum.PUBLISHED.getCode())
                    .latestSummary(summary)
                    .publicUrl(fullPublishUrl)
                    .eventType(ChannelTaskEventTypeEnum.PUBLISHED)
                    .build());
        } catch (BusinessException be) {
            ChannelReplySender.safeReplyText(adapter, inbound,
                    be.getMessage() != null ? be.getMessage() : "发布失败，请确认应用已完成构建。");
        }
    }

    private String resolveLivePptSummary(ChannelTaskPO task) {
        Long convId = task.getConversationId();
        PptDeckPO deck = convId != null ? pptDeckManager.findByConversationId(convId) : null;
        if (deck == null) {
            return null;
        }
        return PptStageEnum.fromCode(deck.getStage())
                .map(stage -> switch (stage) {
                    case OUTLINE -> "大纲生成中";
                    case SLIDES -> "正文生成中";
                    case IMAGES -> formatImageProgressLabel(deck);
                    case RENDER -> "导出渲染中";
                })
                .orElse(null);
    }

    private static String formatImageProgressLabel(PptDeckPO deck) {
        int[] stats = PptDeliveryStrategy.countDeckImageStats(deck);
        return stats[1] > 0 ? ("配图生成中（" + stats[0] + "/" + stats[1] + "）") : "配图生成中";
    }

    private static String toAbsolutePublicUrl(String baseUrl, String pathOrUrl) {
        if (!StringUtils.hasText(pathOrUrl)) {
            return baseUrl;
        }
        String trimmed = pathOrUrl.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        return baseUrl + (trimmed.startsWith("/") ? trimmed : "/" + trimmed);
    }
}
