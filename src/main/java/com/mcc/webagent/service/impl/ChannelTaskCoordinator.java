package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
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
 * 专注处理任务实时进度视图增强与分支会话存活性校验自愈。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ChannelTaskCoordinator {

    private final ChannelAdapterExecutor adapterExecutor;
    private final PptDeckManager pptDeckManager;
    private final ConversationService conversationService;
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
                adapterExecutor.replyText(inbound, archivedReplyMsg);
                return null;
            }
            throw be;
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

    private String formatImageProgressLabel(PptDeckPO deck) {
        int[] stats = PptDeliveryStrategy.countDeckImageStats(deck);
        return stats[1] > 0 ? ("配图生成中（" + stats[0] + "/" + stats[1] + "）") : "配图生成中";
    }
}
