package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.channel.util.PptOutlineFormatter;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArtifactDownloadSignUtils;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelTaskEventManager;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.vo.PublishResultVO;
import com.mcc.webagent.service.ArtifactService;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * IM 渠道任务产物交付、WebApp 发布与消息回复协作者：
 * <ul>
 *   <li>PPT 交付：读取权威大纲并格式化下发，或构造 HMAC 无状态签名下载链接并按渠道策略直传 {@code .pptx}；</li>
 *   <li>WebApp 交付：区分 DM（附工作台 {@code /c/{convId}}）与群聊（绝不下发 403 工作台链接）渲染预览/发布卡片；</li>
 *   <li>单一真相源里程碑记录：各阶段完成回调仅更新 {@code channel_task} 状态、标题、摘要与公开链接，
 *       主干对话直接通过 {@code <recent_channel_tasks>} 读取最新状态，零 {@code AgentState} 改写与缓存驱逐。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ChannelTaskDeliveryHelper {

    private final WebAgentProperties properties;
    private final JwtUtils jwtUtils;
    private final PptDeckManager pptDeckManager;
    private final ArtifactService artifactService;
    private final ConversationService conversationService;
    private final SiteService siteService;
    private final PublishService publishService;
    private final ChannelTaskManager channelTaskManager;
    private final ChannelTaskEventManager channelTaskEventManager;

    /**
     * 轮次终态异步交付回调：按 DM / Group 精准输出文本、权威大纲、{@code .pptx} 与链接，并更新 {@code channel_task}。
     */
    void deliverTurnCompletion(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            boolean isGroup,
            ChannelTaskPO task,
            TurnCompletionResult result) {
        if (result == null) {
            return;
        }
        if (result.finalStatus() == TurnStatusEnum.ERROR) {
            markTaskFailedSilently(task, result.conversationId(), "任务执行异常");
            safeReplyText(adapter, inbound, "处理请求时出现异常，请稍后重试。");
            return;
        }
        if (result.finalStatus() == TurnStatusEnum.STOPPED) {
            recordTaskMilestone(
                    task, result.conversationId(), ChannelTaskStatusEnum.STOPPED, null, "任务已停止", null,
                    ChannelTaskEventTypeEnum.STOPPED);
            safeReplyText(adapter, inbound, "当前任务已停止。");
            return;
        }

        AgentModeEnum mode = result.mode() != null ? result.mode() : AgentModeEnum.CHAT;
        if (mode == AgentModeEnum.WEB_APP) {
            deliverWebAppResult(adapter, inbound, isGroup, task, result);
        } else if (mode == AgentModeEnum.PPT) {
            deliverPptResult(adapter, inbound, isGroup, task, result);
        } else {
            String text = StringUtils.hasText(result.assistantText()) ? result.assistantText() : "处理完成。";
            safeReplyText(adapter, inbound, text);
        }
    }

    /**
     * 为列表中处于 {@code RUNNING} 状态的 PPT 任务拼装关键阶段节点（不修改原始 PO 对象）；
     * {@code WEB_APP} 等其他任务直接沿用续接/发起时已刷新的 {@code latest_summary}。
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
                    case IMAGES -> formatImageProgressLabel("配图生成中", deck);
                    case RENDER -> "导出渲染中";
                    default -> null;
                })
                .orElse(null);
    }

    private static String formatImageProgressLabel(String prefix, PptDeckPO deck) {
        int[] stats = countDeckImageStats(deck);
        if (stats[1] > 0) {
            return prefix + "（" + stats[0] + "/" + stats[1] + "）";
        }
        return prefix;
    }

    /**
     * 统计 PPT 中所有配图块的已生成数量与总数（{@code [readyCount, totalImageBlocks]}）。
     */
    static int[] countDeckImageStats(PptDeckPO deck) {
        if (deck == null || deck.getSlidesJson() == null || deck.getSlidesJson().isEmpty()) {
            return new int[]{0, 0};
        }
        int ready = 0;
        int total = 0;
        for (PptSlideDTO slide : deck.getSlidesJson()) {
            if (slide == null || slide.getBlocks() == null) {
                continue;
            }
            for (PptBlockDTO block : slide.getBlocks()) {
                if (block != null && "image".equalsIgnoreCase(block.getType())) {
                    total++;
                    if (StringUtils.hasText(block.getImageUrl())) {
                        ready++;
                    }
                }
            }
        }
        return new int[]{ready, total};
    }

    /**
     * 处理 {@code /publish [#seq]} 指令及路由命中的网页应用发布请求。
     */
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
            safeReplyText(adapter, inbound,
                    "参数格式有误，请发送 /publish（发布最近一个网页应用）或 /publish #编号。");
            return;
        }

        if (explicitSeq != null) {
            ChannelTaskPO explicitTask = findTaskBySeq(window, recentTasks, explicitSeq);
            if (explicitTask == null || !AgentModeEnum.WEB_APP.matches(explicitTask.getMode())) {
                safeReplyText(adapter, inbound,
                        "未找到编号为 #" + explicitSeq + " 的网页应用任务，请发送 /tasks 查看任务列表。");
                return;
            }
            publishWebAppTask(adapter, inbound, isGroup, ownerUserId, explicitTask);
            return;
        }

        ChannelTaskPO latestWeb = ChannelTaskManager.findLatestTaskByMode(recentTasks, AgentModeEnum.WEB_APP);
        if (latestWeb != null) {
            publishWebAppTask(adapter, inbound, isGroup, ownerUserId, latestWeb);
            return;
        }

        safeReplyText(adapter, inbound,
                "当前聊天窗口暂无可发布的网页应用任务，请先发送 /web <需求> 构建应用，或发送 /tasks 查看任务列表。");
    }

    /**
     * 校验分支会话存在性并发布指定网页应用任务；若会话已在 Web 端删除则自动归档任务卡并提示。
     */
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
        publishWebAppConversation(adapter, inbound, isGroup, ownerUserId, task, branchConv);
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
                safeReplyText(adapter, inbound, archivedReplyMsg);
                return null;
            }
            throw be;
        }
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

    /**
     * 发布指定网页应用分支会话并返回全群/私聊免登公开链接，同时将 {@code channel_task} 更新为 {@code PUBLISHED}。
     */
    void publishWebAppConversation(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            boolean isGroup,
            Long ownerUserId,
            ChannelTaskPO task,
            ConversationDTO webConv) {
        SiteDTO site = siteService.findByConversationId(webConv.getId());
        if (site == null || site.getId() == null) {
            safeReplyText(adapter, inbound, "未找到该任务关联的网页应用，请确认应用已完成构建。");
            return;
        }

        try {
            PublishResultVO published = publishService.publish(
                    new SiteVersionParam(ownerUserId, site.getId(), null));
            String fullPublishUrl = toAbsolutePublicUrl(published.getPublishUrl());
            Integer liveVersion = published.getCurrentVersion();
            String seqPrefix = (task != null && task.getTaskSeq() != null)
                    ? ("【任务 #" + task.getTaskSeq() + "】")
                    : "";

            if (isGroup) {
                safeReplyText(adapter, inbound,
                        seqPrefix + "网页应用 v" + liveVersion + " 已正式发布！全群可直接免登访问：\n"
                                + "公开访问链接：" + fullPublishUrl);
            } else {
                String workbenchUrl = resolvePublicBaseUrl() + "/c/" + webConv.getId();
                safeReplyText(adapter, inbound,
                        seqPrefix + "网页应用 v" + liveVersion + " 已正式发布！\n"
                                + "公开访问链接：" + fullPublishUrl + "\n"
                                + "工作台管理与回滚：" + workbenchUrl);
            }

            String summary = "网页应用 v" + liveVersion + " 已正式发布";
            recordTaskMilestone(
                    task, webConv.getId(), ChannelTaskStatusEnum.PUBLISHED, null, summary, fullPublishUrl,
                    ChannelTaskEventTypeEnum.PUBLISHED);
        } catch (BusinessException be) {
            safeReplyText(adapter, inbound,
                    be.getMessage() != null ? be.getMessage() : "发布失败，请确认应用已完成构建。");
        }
    }

    void safeReplyText(ChannelAdapterStrategy adapter, ChannelInboundMessageDTO inbound, String text) {
        try {
            adapter.sendTextReply(ChannelOutboundReplyDTO.fromInbound(inbound, text));
        } catch (Exception e) {
            log.warn("发送 IM 回复失败（已捕获不中断主流程）：channel={}, scope={}, msgId={}, error={}",
                    inbound.getChannelType().getCode(),
                    inbound.getChatScope() != null ? inbound.getChatScope().getCode() : "unknown",
                    inbound.getMessageId(),
                    e.getMessage());
        }
    }

    String buildHelpText(ChannelChatScopeEnum scope) {
        String baseUrl = resolvePublicBaseUrl();
        if (scope == ChannelChatScopeEnum.GROUP) {
            return "Epsilon 群聊助手可用指令：\n"
                    + "• 直接 @我 提问：常驻主干连续群聊（无需绑定，后台做 PPT/网页期间照常对话）\n"
                    + "• /ppt <主题> 或自然语言：新建独立 PPT 任务卡（需先 /bind）\n"
                    + "• /web <需求> 或自然语言：新建独立网页应用任务卡（需先 /bind）\n"
                    + "• /tasks：查看本群近期任务编号（#1、#2…）与实时进度，支持 #编号 续改或 /publish #编号 发布\n"
                    + "• /publish [#编号]：一键发布网页应用获取全群免登公开链接（需先 /bind）\n"
                    + "• /stop [#编号]：立即停止正在运行中的后台任务（需先 /bind）\n"
                    + "• /new：重置本群主干对话并归档任务列表\n"
                    + "• /bind <8位绑定码>：绑定或切换 Epsilon 账号\n"
                    + "• /help：查看本帮助\n"
                    + "Web 工作台：" + baseUrl;
        }
        return "Epsilon 私聊助手可用指令：\n"
                + "• 直接发文字：智能对话与自动路由（共享你的个人长期记忆，可直接说做 PPT / 做网页 / 改某任务 / 停止任务）\n"
                + "• /ppt <主题>：新建独立 PPT 任务，确认大纲后直传 .pptx 与精修链接\n"
                + "• /web <需求>：新建独立网页应用预览版\n"
                + "• /tasks：查看近期任务编号（#1、#2…）与实时进度，支持 #编号 精准续改或 /publish #编号 发布\n"
                + "• /publish [#编号]：一键发布网页应用并获取免登公开链接\n"
                + "• /stop [#编号]：立即停止正在运行中的后台任务\n"
                + "• /new：重置对话并归档当前任务列表\n"
                + "• /bind <8位绑定码>：绑定或无缝切换 Epsilon 账号\n"
                + "• /help：查看本帮助\n"
                + "Web 工作台：" + baseUrl;
    }

    String resolvePublicBaseUrl() {
        String base = properties.getChannel().getPublicBaseUrl();
        if (!StringUtils.hasText(base)) {
            return "https://www.epsilon.beauty";
        }
        String trimmed = base.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    String toAbsolutePublicUrl(String pathOrUrl) {
        if (!StringUtils.hasText(pathOrUrl)) {
            return resolvePublicBaseUrl();
        }
        String trimmed = pathOrUrl.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        return resolvePublicBaseUrl() + (trimmed.startsWith("/") ? trimmed : "/" + trimmed);
    }

    static String resolveTaskDisplayTitle(ChannelTaskPO task, String fallbackConvTitle, String defaultTitle) {
        if (task != null && StringUtils.hasText(task.getTitle())) {
            return task.getTitle().trim();
        }
        if (StringUtils.hasText(fallbackConvTitle)) {
            return fallbackConvTitle.trim();
        }
        return defaultTitle;
    }

    void replyHeavyTaskAck(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            ChannelTaskPO task,
            String modeCode,
            boolean continuingTask) {
        String seqTag = (task != null && task.getTaskSeq() != null) ? ("任务 #" + task.getTaskSeq()) : "";
        String ackMsg;
        if (AgentModeEnum.WEB_APP.matches(modeCode)) {
            ackMsg = continuingTask && !seqTag.isEmpty()
                    ? "已收到，正在继续迭代" + seqTag + "的网页应用，完成后第一时间发给你…"
                    : (!seqTag.isEmpty()
                            ? "已收到，已为你开启" + seqTag + "，正在构建网页应用预览版，完成后第一时间发给你…"
                            : "已收到，正在为你构建网页应用预览版，完成后第一时间发给你…");
        } else {
            ackMsg = continuingTask && !seqTag.isEmpty()
                    ? "已收到，正在继续处理" + seqTag + "的 PPT，完成后第一时间发给你…"
                    : (!seqTag.isEmpty()
                            ? "已收到，已为你开启" + seqTag + "，正在处理 PPT，完成后第一时间发给你…"
                            : "已收到，正在为你处理 PPT，完成后第一时间发给你…");
        }
        safeReplyText(adapter, inbound, ackMsg);
    }

    void replyClarifyOptions(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String question,
            List<ChannelTaskPO> candidateTasks) {
        String safeQuestion = StringUtils.hasText(question) ? question.trim() : "当前有多个候选任务，请问你要操作哪一个？";
        StringBuilder reply = new StringBuilder(256);
        reply.append(safeQuestion)
                .append("（").append(ChannelIngressServiceImpl.CLARIFY_TTL_SECONDS).append(" 秒内直接回复编号如 #")
                .append(candidateTasks.get(0).getTaskSeq())
                .append(" 或 ").append(candidateTasks.get(0).getTaskSeq()).append(" 即可继续）\n");
        for (ChannelTaskPO task : candidateTasks) {
            String modeLabel = AgentModeEnum.WEB_APP.matches(task.getMode()) ? "网页应用" : "PPT";
            String statusLabel = ChannelTaskStatusEnum.fromCode(task.getStatus())
                    .map(ChannelTaskStatusEnum::getDisplayLabel)
                    .orElse("处理中");
            reply.append('#').append(task.getTaskSeq())
                    .append(" [").append(modeLabel).append("] ")
                    .append(resolveTaskDisplayTitle(task, null, "未命名任务"))
                    .append(" · ").append(statusLabel).append('\n');
        }
        safeReplyText(adapter, inbound, reply.toString().trim());
    }

    void replyBareTaskSeqUsageHint(ChannelAdapterStrategy adapter, ChannelInboundMessageDTO inbound, ChannelTaskPO task) {
        boolean isWebApp = AgentModeEnum.WEB_APP.matches(task.getMode());
        String modeLabel = isWebApp ? "网页应用" : "PPT";
        String title = resolveTaskDisplayTitle(task, null, "未命名任务");
        String hint = isWebApp
                ? "请在 #" + task.getTaskSeq() + " 后附上修改需求（例如：#" + task.getTaskSeq()
                        + " 把主按钮改成暖橙色），或发送 /publish #" + task.getTaskSeq() + " 一键发布。"
                : "请在 #" + task.getTaskSeq() + " 后附上修改需求（例如：#" + task.getTaskSeq()
                        + " 换成深蓝科技主题），或回复「确认」生成完整 PPT。";
        safeReplyText(adapter, inbound,
                "已定位任务 #" + task.getTaskSeq() + " [" + modeLabel + "] " + title + "。\n" + hint);
    }

    void replyGroupUnboundPermissionDenied(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            boolean boundAccountDisabled,
            String featureName,
            String actionDesc) {
        safeReplyText(adapter, inbound,
                boundAccountDisabled
                        ? "你绑定的 Epsilon 账号当前已停用或不可用，暂无法使用" + featureName + "，请联系管理员。"
                        : "群聊" + actionDesc + "需先绑定 Epsilon 账号：\n"
                                + "请打开 " + resolvePublicBaseUrl()
                                + " 个人中心 → 账号安全获取 8 位绑定码，然后在此回复 /bind <绑定码>。");
    }

    void replyOutlineProtectionForUnbound(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            boolean boundAccountDisabled) {
        safeReplyText(adapter, inbound,
                boundAccountDisabled
                        ? "你绑定的 Epsilon 账号当前已停用或不可用，暂无法操作群聊 PPT，请联系管理员。"
                        : "当前群正处于 PPT 大纲确认中，请先回复 /bind <绑定码> 绑定账号参与协作，或由已绑定成员发送 /new 切回普通对话。");
    }

    void replyDmBindGuide(ChannelAdapterStrategy adapter, ChannelInboundMessageDTO inbound) {
        safeReplyText(adapter, inbound,
                "请先绑定你的 Epsilon 账号后使用：\n"
                        + "1. 登录 " + resolvePublicBaseUrl() + " → 个人中心 → 账号安全\n"
                        + "2. 点击生成 8 位绑定码\n"
                        + "3. 在此回复：/bind <8位绑定码>");
    }

    void replyBindSuccess(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            ChannelChatScopeEnum scope,
            ChannelBindConsumeResultDTO result) {
        String displayName = StringUtils.hasText(result.nickname()) ? result.nickname().trim() : "Epsilon 用户";
        String reply;
        if (result.switchedFromPrevious()) {
            reply = "已成功切换绑定至 Epsilon 账号「" + displayName + "」。";
        } else if (scope == ChannelChatScopeEnum.GROUP) {
            reply = "已成功绑定 Epsilon 账号「" + displayName + "」，现在可以在群内直接自然语言或使用 /ppt、/web 协同创作！";
        } else {
            reply = "已成功绑定 Epsilon 账号「" + displayName + "」，现在可以直接对话，或发送 /ppt <主题>、/web <需求>！";
        }
        safeReplyText(adapter, inbound, reply);
    }

    private void deliverWebAppResult(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            boolean isGroup,
            ChannelTaskPO task,
            TurnCompletionResult result) {
        String baseText = StringUtils.hasText(result.assistantText())
                ? result.assistantText()
                : "网页应用预览版已构建完成。";
        if (result.builtSiteVersionInTurn() != null) {
            int ver = result.builtSiteVersionInTurn();
            String seqTag = (task != null && task.getTaskSeq() != null) ? ("【任务 #" + task.getTaskSeq() + "】") : "";
            String publishHint = (task != null && task.getTaskSeq() != null)
                    ? ("/publish #" + task.getTaskSeq() + "（或直接回复 /publish）")
                    : "/publish";

            if (isGroup) {
                String reply = baseText
                        + "\n\n" + seqTag + "预览版本 v" + ver + " 已就绪（尚未发布）。\n"
                        + "已绑定成员回复 " + publishHint + " 即可一键发布获取全群免登访问链接！";
                safeReplyText(adapter, inbound, reply);
            } else {
                String workbenchUrl = resolvePublicBaseUrl() + "/c/" + result.conversationId();
                String reply = baseText
                        + "\n\n" + seqTag + "预览版本 v" + ver + " 已就绪（尚未发布）。\n"
                        + "直接回复 " + publishHint + " 即可一键发布获取免登公开链接；\n"
                        + "工作台预览与编辑：" + workbenchUrl;
                safeReplyText(adapter, inbound, reply);
            }

            String briefHighlight = extractCompactSnippet(baseText, 64);
            String summary = StringUtils.hasText(briefHighlight)
                    ? ("预览版 v" + ver + " 已就绪（尚未发布）：" + briefHighlight)
                    : ("预览版 v" + ver + " 已就绪（尚未发布）");
            recordTaskMilestone(
                    task, result.conversationId(), ChannelTaskStatusEnum.PREVIEW, null, summary, null,
                    ChannelTaskEventTypeEnum.PREVIEW_READY);
            log.info("IM WebApp 预览版交付完成：channel={}, convId={}, taskSeq={}, version={}",
                    inbound.getChannelType().getCode(), result.conversationId(),
                    task != null ? task.getTaskSeq() : null, ver);
            return;
        }
        safeReplyText(adapter, inbound, baseText);
    }

    private void deliverPptResult(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            boolean isGroup,
            ChannelTaskPO task,
            TurnCompletionResult result) {
        String stage = result.pptStageInTurn() != null ? result.pptStageInTurn().trim() : "";
        if ("outline".equalsIgnoreCase(stage)) {
            PptDeckPO deck = pptDeckManager.findByConversationId(result.conversationId());
            String seqPrefix = (task != null && task.getTaskSeq() != null)
                    ? ("【任务 #" + task.getTaskSeq() + "】\n")
                    : "";
            if (deck != null && deck.getOutlineJson() != null) {
                safeReplyText(adapter, inbound, seqPrefix + PptOutlineFormatter.formatForIm(deck));
            } else {
                String fallback = StringUtils.hasText(result.assistantText())
                        ? result.assistantText()
                        : "PPT 大纲已生成，请回复「确认」开始生成完整演示文稿。";
                safeReplyText(adapter, inbound, seqPrefix + fallback);
            }

            String deckTitle = resolveDeckTitle(deck, task);
            int slideCount = (deck != null && deck.getOutlineJson() != null && deck.getOutlineJson().getSlides() != null)
                    ? deck.getOutlineJson().getSlides().size()
                    : 0;
            String summary = slideCount > 0
                    ? ("《" + deckTitle + "》大纲已生成（共 " + slideCount + " 页），待确认")
                    : ("《" + deckTitle + "》大纲已生成，待确认");
            recordTaskMilestone(
                    task, result.conversationId(), ChannelTaskStatusEnum.OUTLINE_DRAFT, deckTitle, summary, null,
                    ChannelTaskEventTypeEnum.OUTLINE_READY);
            return;
        }

        if ("ready".equalsIgnoreCase(stage) && result.pptArtifactIdInTurn() != null) {
            deliverReadyPptFile(adapter, inbound, isGroup, task, result.conversationId(), result.pptArtifactIdInTurn());
            return;
        }

        String text = StringUtils.hasText(result.assistantText()) ? result.assistantText() : "处理完成。";
        safeReplyText(adapter, inbound, text);
    }

    private void deliverReadyPptFile(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            boolean isGroup,
            ChannelTaskPO task,
            Long conversationId,
            Long artifactId) {
        String publicBaseUrl = resolvePublicBaseUrl();
        String secret = ArtifactDownloadSignUtils.resolveEffectiveSecret(
                properties.getChannel().getDownloadSignSecret(),
                jwtUtils.getEffectiveSecretRaw());
        PptDeckPO deck = conversationId != null ? pptDeckManager.findByConversationId(conversationId) : null;
        String deckTitle = resolveDeckTitle(deck, task);
        String displayFilename = PptDeckManager.buildPptxFilename(deckTitle);
        String signedUrl = ArtifactDownloadSignUtils.buildPublicDownloadUrl(
                publicBaseUrl,
                artifactId,
                displayFilename,
                properties.getChannel().getDownloadSignTtlSeconds(),
                secret);

        boolean adapterPrefersPublicUrl = adapter.prefersPublicFileUrl(signedUrl);

        byte[] fileBytes = null;
        String contentType = PptDeckManager.PPTX_CONTENT_TYPE;

        if (!adapterPrefersPublicUrl) {
            try {
                ArtifactDownloadDTO download = artifactService.openPublicSignedDownload(artifactId);
                if (download != null) {
                    if (StringUtils.hasText(download.filename())) {
                        displayFilename = download.filename().trim();
                    }
                    if (StringUtils.hasText(download.contentType())) {
                        contentType = download.contentType().trim();
                    }
                    if (download.stream() != null) {
                        try (InputStream in = download.stream()) {
                            fileBytes = in.readAllBytes();
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("读取 PPT 产物字节流失败（将仅下发 HMAC 签名直链），artifactId={}, error={}",
                        artifactId, e.getMessage());
            }
        }

        if (adapterPrefersPublicUrl || (fileBytes != null && fileBytes.length > 0)) {
            try {
                adapter.sendFileReply(ChannelFileReplyParam.builder()
                        .reply(ChannelOutboundReplyDTO.fromInbound(inbound, ""))
                        .filename(displayFilename)
                        .fileBytes(fileBytes)
                        .publicSignedUrl(signedUrl)
                        .contentType(contentType)
                        .build());
                log.info("通过 IM 渠道直传 .pptx 成功：channel={}, artifactId={}, filename={}, preferUrl={}",
                        inbound.getChannelType().getCode(), artifactId, displayFilename, adapterPrefersPublicUrl);
            } catch (Exception e) {
                log.warn("通过 IM 渠道直传 .pptx 失败（将降级附带签名下载直链），channel={}, artifactId={}, error={}",
                        inbound.getChannelType().getCode(), artifactId, e.getMessage());
            }
        }

        StringBuilder summaryBuf = new StringBuilder(256);
        if (task != null && task.getTaskSeq() != null) {
            summaryBuf.append("【任务 #").append(task.getTaskSeq()).append("】");
        }
        summaryBuf.append("PPT 已生成完毕！\n下载链接：").append(signedUrl);
        if (!isGroup && conversationId != null) {
            summaryBuf.append("\n工作台在线精修：").append(publicBaseUrl).append("/c/").append(conversationId);
        }
        safeReplyText(adapter, inbound, summaryBuf.toString());

        String taskSummary = buildReadyPptSummary(deckTitle, deck);
        recordTaskMilestone(
                task, conversationId, ChannelTaskStatusEnum.READY, deckTitle, taskSummary, signedUrl,
                ChannelTaskEventTypeEnum.PPT_READY);
        log.info("IM PPT 成品交付完成：channel={}, convId={}, taskSeq={}, artifactId={}",
                inbound.getChannelType().getCode(), conversationId,
                task != null ? task.getTaskSeq() : null, artifactId);
    }

    private void recordTaskMilestone(
            ChannelTaskPO task,
            Long branchConvId,
            ChannelTaskStatusEnum newStatus,
            String updatedTitle,
            String latestSummary,
            String publicUrl,
            ChannelTaskEventTypeEnum eventType) {
        try {
            ChannelTaskPO targetTask = task != null
                    ? task
                    : (branchConvId != null ? channelTaskManager.findByConversationId(branchConvId) : null);
            if (targetTask != null && targetTask.getId() != null) {
                channelTaskManager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                        .taskId(targetTask.getId())
                        .status(newStatus != null ? newStatus.getCode() : null)
                        .title(StringUtils.hasText(updatedTitle) ? updatedTitle.trim() : null)
                        .latestSummary(latestSummary)
                        .publicUrl(publicUrl)
                        .build());
                if (eventType != null && channelTaskEventManager != null && StringUtils.hasText(latestSummary)) {
                    channelTaskEventManager.insertEventForTask(targetTask, eventType, null, latestSummary);
                }
            }
        } catch (Exception e) {
            log.warn("更新分支任务进度失败（已捕获不中断 IM 交付）：branchConvId={}, error={}",
                    branchConvId, e.getMessage());
        }
    }

    private void markTaskFailedSilently(ChannelTaskPO task, Long convId, String reason) {
        recordTaskMilestone(
                task, convId, ChannelTaskStatusEnum.FAILED, null, reason, null,
                ChannelTaskEventTypeEnum.FAILED);
    }

    private static String buildReadyPptSummary(String deckTitle, PptDeckPO deck) {
        int slideCount = (deck != null && deck.getSlidesJson() != null) ? deck.getSlidesJson().size() : 0;
        Integer rev = deck != null ? deck.getRevision() : null;
        int[] imgStats = countDeckImageStats(deck);
        StringBuilder sb = new StringBuilder(96);
        sb.append("《").append(deckTitle).append("》");
        if (rev != null && rev > 0) {
            sb.append("v").append(rev).append(' ');
        }
        sb.append("已导出 .pptx");
        if (slideCount > 0 || imgStats[1] > 0) {
            sb.append("（");
            if (slideCount > 0) {
                sb.append("共 ").append(slideCount).append(" 页");
            }
            if (imgStats[1] > 0) {
                if (slideCount > 0) {
                    sb.append("，");
                }
                if (imgStats[0] < imgStats[1]) {
                    sb.append("配图 ").append(imgStats[0]).append('/').append(imgStats[1]).append(" 成功，部分降级占位");
                } else {
                    sb.append("配图 ").append(imgStats[0]).append('/').append(imgStats[1]).append(" 完整");
                }
            }
            sb.append("）");
        }
        return sb.toString();
    }

    private static String extractCompactSnippet(String rawText, int maxLen) {
        if (!StringUtils.hasText(rawText)) {
            return "";
        }
        String singleLine = rawText.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (singleLine.length() <= maxLen) {
            return singleLine;
        }
        return singleLine.substring(0, Math.max(1, maxLen - 1)) + "…";
    }

    private static String resolveDeckTitle(PptDeckPO deck, ChannelTaskPO task) {
        if (deck != null) {
            PptOutlineDTO outline = deck.getOutlineJson();
            if (outline != null && StringUtils.hasText(outline.getTitle())) {
                return outline.getTitle().trim();
            }
            if (StringUtils.hasText(deck.getTitle())) {
                return deck.getTitle().trim();
            }
        }
        return resolveTaskDisplayTitle(task, null, "演示文稿");
    }
}
