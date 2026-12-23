package com.mcc.webagent.service.impl;

import com.mcc.webagent.channel.router.ChannelRouteDecision;
import com.mcc.webagent.channel.router.ChannelRouter;
import com.mcc.webagent.channel.util.ChannelContextFormatter;
import com.mcc.webagent.channel.util.ChannelReplyTemplates;
import com.mcc.webagent.channel.util.GroupSpeakerLabelUtils;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelRouteActionEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArtifactFileUtils;
import com.mcc.webagent.common.util.ExpiringCache;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelAttachmentManager;
import com.mcc.webagent.manager.ChannelBindingManager;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.param.ChannelBindByCodeParam;
import com.mcc.webagent.model.param.ChannelChatBindingParam;
import com.mcc.webagent.model.param.ChannelIdentityQueryParam;
import com.mcc.webagent.model.param.ChannelRouteParam;
import com.mcc.webagent.model.param.ChannelTaskCreateParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.param.CreateChannelConversationParam;
import com.mcc.webagent.model.param.InternalSubmitTurnParam;
import com.mcc.webagent.model.param.MessageDeltaQueryParam;
import com.mcc.webagent.model.po.ChannelConversationBindingPO;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.vo.ArtifactUploadVO;
import com.mcc.webagent.service.ChannelBindService;
import com.mcc.webagent.cache.CacheService;
import com.mcc.webagent.service.ChannelIngressService;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.TurnService;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
import com.mcc.webagent.strategy.channel.delivery.ChannelDeliveryContext;
import com.mcc.webagent.strategy.channel.delivery.ChannelDeliveryExecutor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * IM 多渠道 SuperAgent 主干-分支双轨入站编排总控服务（飞书 / QQ 机器人共用）：
 * <ol>
 *   <li>入站防护：基于 {@link ExpiringCache} 实现 15 分钟有界事件去重与 120s CLARIFY 态缓存，
 *       无阻塞窗口锁（由 DB 唯一键与 {@code TURN_ACTIVE_CONFLICT} 兜底并发），群小时限流收敛至单 Redis Hash；</li>
 *   <li>身份鉴权：前置放行 {@code /bind} / {@code /help}，私聊强制绑定 / 群聊系统服务号与停用态校验；</li>
 *   <li>统一路由：由唯一 {@link ChannelRouter} 完成 0ms 扁平指令、显式 {@code #编号}、唯一大纲确认与轻量 LLM 意图分类，
 *       单 {@code switch} 清晰派发主干对话与分支任务；</li>
 *   <li>主干-分支编排：主干即时注入 {@code <recent_channel_tasks>}（{@code channel_task} 单一真相源），
 *       新建分支 Inline 注入主干原文，续接分支附带 {@code <recent_trunk_delta>}；全部轮次默认开启思考 + 联网搜索。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ChannelIngressServiceImpl implements ChannelIngressService {


    static final long CLARIFY_TTL_SECONDS = 120L;

    private static final long EVENT_DEDUP_TTL_MS = Duration.ofMinutes(15).toMillis();
    private static final int EVENT_DEDUP_MAX_CAP = 10_000;
    private static final long CLARIFY_TTL_MS = Duration.ofSeconds(CLARIFY_TTL_SECONDS).toMillis();
    private static final int CLARIFY_MAX_CAP = 2_000;
    private static final long GROUP_LIMIT_TTL_HOURS = 2L;
    private static final DateTimeFormatter HOUR_BUCKET_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHH");

    private static final int TRUNK_INLINE_MESSAGES = 10;
    private static final int TRUNK_INLINE_MAX_CHARS = 3000;
    private static final int DELTA_MAX_MESSAGES = 4;
    private static final int DELTA_MAX_CHARS = 1200;
    private static final int MAX_RECENT_TASKS = 5;
    private static final int MAX_RECENT_ACTIVITY_EVENTS = 8;
    private static final int TRUNK_ACTIVITY_MAX_CHARS = 1000;
    private static final int TASK_INSTRUCTION_SUMMARY_MAX_CHARS = 120;
    private static final int ROUTER_TRUNK_CONTEXT_CAP = 8;

    private final WebAgentProperties properties;
    private final ChannelAdapterExecutor adapterExecutor;
    private final ChannelRouter channelRouter;
    private final ChannelDeliveryExecutor deliveryExecutor;
    private final ChannelTaskCoordinator taskCoordinator;
    private final ChannelBindService channelBindService;
    private final ChannelBindingManager channelBindingManager;
    private final ChannelTaskManager channelTaskManager;
    private final UserAccountManager userAccountManager;
    private final ConversationService conversationService;
    private final TurnService turnService;
    private final TurnPersistenceManager turnPersistenceManager;
    private final CacheService cacheService;
    private final ChannelAttachmentManager channelAttachmentManager;

    private final ExpiringCache<Boolean> eventDedupCache = new ExpiringCache<>(EVENT_DEDUP_MAX_CAP);
    private final ExpiringCache<PendingClarifyState> clarifyCache = new ExpiringCache<>(CLARIFY_MAX_CAP);

    private enum GroupLimitKind {
        CHAT("chat", "本群本小时对话次数已达上限，请稍后再试。"),
        PPT("ppt", "本群本小时 PPT 生成次数已达上限，请稍后再试。"),
        TASK("task", "本群本小时 Task 任务次数已达上限，请稍后再试。");

        private final String field;
        private final String exceededReply;

        GroupLimitKind(String field, String exceededReply) {
            this.field = field;
            this.exceededReply = exceededReply;
        }
    }

    @Data
    @AllArgsConstructor
    private static class PendingClarifyState {
        private String originalText;
        private ChannelRouteActionEnum originalAction;
        private List<Integer> candidateSeqs;
    }

    /**
     * 单条入站消息的窗口编排上下文（标准 Lombok {@code @Data @Builder}，仅保留不可派生的核心状态字段）。
     */
    @Data
    @Builder
    private static class WindowContext {
        private ChannelInboundMessageDTO inbound;
        private ChannelTaskWindowParam window;
        private Long ownerUserId;
        private boolean boundUser;
        private boolean boundAccountDisabled;
        private String speakerLabel;
        private ChannelConversationBindingPO trunkBinding;
        private ConversationDTO trunkConv;
        @Builder.Default
        private List<ChannelTaskPO> recentTasks = List.of();
        @Builder.Default
        private List<ChannelTaskEventPO> recentEvents = List.of();
        @Builder.Default
        private List<ArtifactUploadVO> attachments = List.of();

        boolean isGroup() {
            return inbound.getChatScope() == ChannelChatScopeEnum.GROUP;
        }

        String resolveAgentUserKey() {
            return isGroup()
                    ? ("group:" + window.getChannelType() + ":" + window.getExternalChatId())
                    : String.valueOf(ownerUserId);
        }

        List<String> attachmentFilenames() {
            return attachments.isEmpty()
                    ? List.of()
                    : attachments.stream().map(ArtifactUploadVO::getFilename).toList();
        }

        String speakerPromptPrefix() {
            return isGroup() && StringUtils.hasText(speakerLabel)
                    ? GroupSpeakerLabelUtils.buildPromptPrefix(speakerLabel)
                    : "";
        }

        String senderLabelForTurn() {
            return isGroup() ? speakerLabel : null;
        }
    }

    @Override
    public void handleInbound(ChannelInboundMessageDTO inbound) {
        if (inbound == null || inbound.getChannelType() == null || !inbound.getChannelType().isImChannel()) {
            return;
        }
        if (adapterExecutor.findStrategy(inbound.getChannelType()).isEmpty()
                || !properties.getChannel().isChannelEnabled(inbound.getChannelType())) {
            log.debug("忽略未注册或未启用的 IM 渠道消息：channel={}", inbound.getChannelType());
            return;
        }
        if (!tryAcquireEventDedup(inbound.getChannelType().getCode(), inbound.getEventId())) {
            log.debug("忽略重复 IM 入站事件：channel={}, eventId={}",
                    inbound.getChannelType().getCode(), inbound.getEventId());
            return;
        }
        if (inbound.isUnsupportedMessageType()) {
            adapterExecutor.replyText(inbound, "当前支持文字、常见文件与图片消息，暂不支持语音/卡片类型（回复 /help 查看帮助）。");
            return;
        }

        // 入口一次归一化 appId 与 chatScope，下游所有方法只传 inbound
        inbound.setAppId(resolveEffectiveAppId(inbound));
        if (inbound.getChatScope() == null) {
            inbound.setChatScope(ChannelChatScopeEnum.DM);
        }
        try {
            processInbound(inbound);
        } catch (Exception e) {
            log.error("处理 IM 入站消息未捕获异常：channel={}, scope={}, eventId={}, error={}",
                    inbound.getChannelType().getCode(), inbound.getChatScope().getCode(), inbound.getEventId(), e.getMessage(), e);
            adapterExecutor.replyText(inbound, "服务暂时开小差了，请稍后重试。");
        }
    }

    private void processInbound(ChannelInboundMessageDTO inbound) {
        if (CollectionUtils.isEmpty(inbound.getAttachments())) {
            ChannelRouteDecision quick = channelRouter.parseQuickCommand(inbound.getTextContent());
            if (quick != null) {
                if (quick.action() == ChannelRouteActionEnum.BIND) {
                    handleBindCommand(inbound, quick.argument());
                } else {
                    adapterExecutor.replyText(inbound,
                            ChannelReplyTemplates.helpText(inbound.getChatScope(), properties.getChannel().resolvePublicBaseUrl()));
                }
                return;
            }
        }

        WindowContext ctx = inbound.getChatScope() == ChannelChatScopeEnum.GROUP
                ? resolveGroupContext(inbound)
                : resolveDmContext(inbound);
        if (ctx != null) {
            orchestrateWindowMessage(ctx);
        }
    }

    private WindowContext resolveDmContext(ChannelInboundMessageDTO inbound) {
        String identityScope = resolveBindIdentityScope(inbound.getChannelType(), ChannelChatScopeEnum.DM);
        ChannelUserIdentityPO identity = channelBindingManager.findActiveIdentity(ChannelIdentityQueryParam.builder()
                .channelType(inbound.getChannelType().getCode())
                .appId(inbound.getAppId())
                .identityScope(identityScope)
                .externalGroupId("")
                .externalUserId(inbound.getExternalUserId())
                .build());
        if (identity == null || identity.getUserId() == null) {
            adapterExecutor.replyText(inbound,
                    ChannelReplyTemplates.dmBindGuide(properties.getChannel().resolvePublicBaseUrl()));
            return null;
        }

        Long ownerUserId = identity.getUserId();
        UserPO activeOwner = resolveActiveUserOrNull(ownerUserId);
        if (activeOwner == null) {
            log.warn("拦截已停用或失效用户的 IM 私聊请求：channel={}, userId={}, extUserId={}",
                    inbound.getChannelType().getCode(), ownerUserId, inbound.getExternalUserId());
            adapterExecutor.replyText(inbound, "你的 Epsilon 账号当前已停用或不可用，请联系管理员处理。");
            return null;
        }

        ChannelTaskWindowParam window = ChannelTaskWindowParam.of(
                inbound.getChannelType().getCode(), inbound.getAppId(),
                ChannelChatScopeEnum.DM.getCode(), inbound.resolveBindingChatId());
        String creatorLabel = StringUtils.hasText(activeOwner.getNickname())
                ? activeOwner.getNickname().trim()
                : safePart(inbound.getExternalNickname());
        return WindowContext.builder()
                .inbound(inbound)
                .window(window)
                .ownerUserId(ownerUserId)
                .boundUser(true)
                .speakerLabel(creatorLabel)
                .build();
    }

    private WindowContext resolveGroupContext(ChannelInboundMessageDTO inbound) {
        Long groupBotUserId = properties.getChannel().getGroupBotUserId();
        if (groupBotUserId == null || groupBotUserId <= 0L) {
            log.error("IM 群聊未配置系统群服务账号 webagent.channel.group-bot-user-id");
            adapterExecutor.replyText(inbound, "群聊助手尚未完成服务账号配置，请联系管理员设置系统群服务账号。");
            return null;
        }
        try {
            userAccountManager.findActiveUserById(groupBotUserId);
        } catch (BusinessException be) {
            log.error("IM 群聊系统服务账号无效或已被禁用：groupBotUserId={}, error={}",
                    groupBotUserId, be.getMessage());
            adapterExecutor.replyText(inbound, "群聊助手服务账号暂不可用，请联系管理员检查配置。");
            return null;
        }

        ChannelUserIdentityPO boundIdentity = channelBindingManager.findActiveIdentityForGroup(
                ChannelIdentityQueryParam.builder()
                        .channelType(inbound.getChannelType().getCode())
                        .appId(inbound.getAppId())
                        .externalGroupId(inbound.getExternalGroupId())
                        .externalUserId(inbound.getExternalUserId())
                        .build());
        UserPO activeBoundUser = null;
        boolean boundAccountDisabled = false;
        if (boundIdentity != null && boundIdentity.getUserId() != null) {
            activeBoundUser = resolveActiveUserOrNull(boundIdentity.getUserId());
            if (activeBoundUser == null) {
                log.warn("群聊发送者绑定的 Epsilon 账号已停用或不可用，降级撤销其绑定态：channel={}, userId={}, extUserId={}",
                        inbound.getChannelType().getCode(), boundIdentity.getUserId(), inbound.getExternalUserId());
                boundAccountDisabled = true;
                boundIdentity = null;
            }
        }

        String speakerLabel = GroupSpeakerLabelUtils.resolve(
                activeBoundUser != null ? activeBoundUser.getNickname() : null,
                inbound.getExternalNickname(),
                inbound.getChannelType().getCode(),
                inbound.getExternalGroupId(),
                inbound.getExternalUserId());

        ChannelTaskWindowParam window = ChannelTaskWindowParam.of(
                inbound.getChannelType().getCode(), inbound.getAppId(),
                ChannelChatScopeEnum.GROUP.getCode(), inbound.resolveBindingChatId());
        return WindowContext.builder()
                .inbound(inbound)
                .window(window)
                .ownerUserId(groupBotUserId)
                .boundUser(boundIdentity != null)
                .boundAccountDisabled(boundAccountDisabled)
                .speakerLabel(speakerLabel)
                .build();
    }

    private void orchestrateWindowMessage(WindowContext ctx) {
        loadOrHealTrunkState(ctx);
        List<ChannelTaskPO> rawTasks = channelTaskManager.listRecentActiveTasks(ctx.getWindow(), MAX_RECENT_TASKS);
        ctx.setRecentTasks(taskCoordinator.enrichTasksWithLiveProgress(rawTasks));
        ctx.setRecentEvents(loadRecentWindowEvents(ctx.getWindow(), ctx.getRecentTasks()));

        String rawText = ctx.getInbound().getTextContent() != null ? ctx.getInbound().getTextContent().trim() : "";
        if (!ctx.isBoundUser()) {
            orchestrateUnboundUser(ctx, rawText);
        } else {
            orchestrateBoundUser(ctx, rawText);
        }
    }

    /**
     * 未绑定用户（仅群聊访客）编排分支：拒收文件附件、不走澄清与 LLM 路由，仅放行规则指令与允许的群内闲聊。
     */
    private void orchestrateUnboundUser(WindowContext ctx, String rawText) {
        if (channelAttachmentManager.hasDirectOrCachedQuoted(ctx.getInbound(), ctx.getWindow())) {
            adapterExecutor.replyText(ctx.getInbound(), ChannelReplyTemplates.groupUnboundPermissionDenied(
                    ctx.isBoundAccountDisabled(),
                    "群聊文件上传处理",
                    "发送文件或图片处理任务",
                    properties.getChannel().resolvePublicBaseUrl()));
            return;
        }
        ChannelRouteDecision decision = channelRouter.route(ChannelRouteParam.builder()
                .rawText(rawText)
                .scope(ctx.getInbound().getChatScope())
                .allowLlmRouter(false)
                .recentTasks(ctx.getRecentTasks())
                .recentTrunkMessages(List.of())
                .recentEvents(ctx.getRecentEvents())
                .attachedFilenames(List.of())
                .build());
        if (blockUnboundGroupAction(ctx, decision)) {
            return;
        }
        if (decision.action() == ChannelRouteActionEnum.DIRECT_CHAT
                && !properties.getChannel().isAllowUnboundGroupChat()) {
            adapterExecutor.replyText(ctx.getInbound(), "当前群聊需先绑定 Epsilon 账号才可对话，请登录 "
                    + properties.getChannel().resolvePublicBaseUrl()
                    + " 获取绑定码后回复 /bind <绑定码>。");
            return;
        }
        dispatchRouteDecision(ctx, rawText, decision);
    }

    /**
     * 已绑定用户（私聊或已绑定群成员）编排分支：附件入库/文档暂存 → 待澄清响应 → 完整路由 → 动作派发。
     */
    private void orchestrateBoundUser(WindowContext ctx, String rawText) {
        boolean hadInboundAttachments = !CollectionUtils.isEmpty(ctx.getInbound().getAttachments())
                || StringUtils.hasText(ctx.getInbound().getQuotedMessageRefKey());
        List<ArtifactUploadVO> currentAttachments = channelAttachmentManager.ingestInboundAttachments(
                ctx.getInbound(), ctx.getWindow(), ctx.getOwnerUserId());
        if (!StringUtils.hasText(rawText) && hadInboundAttachments && currentAttachments.isEmpty()) {
            return;
        }
        boolean hasDocument = currentAttachments.stream()
                .anyMatch(att -> !FileSceneEnum.isSafeInlineImageExtension(ArtifactFileUtils.extractExtension(att.getFilename())));
        if (!StringUtils.hasText(rawText) && hasDocument) {
            List<ArtifactUploadVO> staged = channelAttachmentManager.stagePending(
                    ctx.getWindow(), ctx.getInbound().getExternalUserId(), currentAttachments);
            adapterExecutor.replyText(ctx.getInbound(), ChannelReplyTemplates.stagedDocumentsAck(
                    staged.stream().map(ArtifactUploadVO::getFilename).toList()));
            return;
        }
        if (currentAttachments.isEmpty() && resolveClarifyReplyIfPending(ctx)) {
            return;
        }
        ctx.setAttachments(channelAttachmentManager.peekMergedPending(
                ctx.getWindow(), ctx.getInbound().getExternalUserId(), currentAttachments));

        List<ChatMessagePO> recentTrunkMsgs = (properties.getChannel().getRouter().isEnabled()
                && !rawText.startsWith("/")
                && !rawText.startsWith("#")
                && !rawText.startsWith("＃"))
                ? loadRecentTrunkMessagesForRouter(ctx.getTrunkConv())
                : List.of();
        ChannelRouteDecision decision = channelRouter.route(ChannelRouteParam.builder()
                .rawText(rawText)
                .scope(ctx.getInbound().getChatScope())
                .allowLlmRouter(true)
                .recentTasks(ctx.getRecentTasks())
                .recentTrunkMessages(recentTrunkMsgs)
                .recentEvents(ctx.getRecentEvents())
                .attachedFilenames(ctx.attachmentFilenames())
                .build());
        dispatchRouteDecision(ctx, rawText, decision);
    }

    private void dispatchRouteDecision(WindowContext ctx, String rawText, ChannelRouteDecision decision) {
        switch (decision.action()) {
            case BIND -> handleBindCommand(ctx.getInbound(), decision.argument());
            case HELP -> adapterExecutor.replyText(ctx.getInbound(), ChannelReplyTemplates.helpText(
                    ctx.getInbound().getChatScope(), properties.getChannel().resolvePublicBaseUrl()));
            case LIST_TASKS -> adapterExecutor.replyText(
                    ctx.getInbound(), ChannelContextFormatter.formatTaskListForUser(ctx.getRecentTasks()));
            case NEW_CHAT -> handleNewChat(ctx);
            case START_PPT -> dispatchNewBranchTask(ctx, decision, AgentModeEnum.PPT);
            case START_TASK -> dispatchNewBranchTask(ctx, decision, AgentModeEnum.TASK);
            case CONTINUE_TASK -> handleContinueTask(ctx, rawText, decision);
            case STOP_TASK -> handleStopTaskCommand(ctx, decision.targetTaskSeq(), decision.argument());
            case CLARIFY -> handleClarifyDecision(ctx, rawText, decision);
            case DIRECT_CHAT -> handleDirectChat(ctx, rawText);
        }
    }

    private void handleNewChat(WindowContext ctx) {
        clarifyCache.remove(buildClarifyKey(ctx));
        channelAttachmentManager.clearPending(ctx.getWindow(), ctx.getInbound().getExternalUserId());
        if (ctx.getTrunkBinding() != null && ctx.getTrunkBinding().getId() != null) {
            channelBindingManager.clearTrunkConversation(ctx.getTrunkBinding().getId());
        }
        channelTaskManager.archiveWindowTasks(ctx.getWindow());
        adapterExecutor.replyText(ctx.getInbound(), "已开启新对话，请直接发送你的问题，或发送 /ppt <主题>、/task <需求>。");
    }

    private void handleContinueTask(WindowContext ctx, String rawText, ChannelRouteDecision decision) {
        ChannelTaskPO targetTask = taskCoordinator.findTaskBySeq(
                ctx.getWindow(), ctx.getRecentTasks(), decision.targetTaskSeq());
        if (targetTask == null) {
            handleDirectChat(ctx, rawText);
            return;
        }
        String arg = ChannelRouteActionEnum.CONTINUE_TASK.resolvePrompt(decision.argument(), ctx.attachmentFilenames());
        if (!StringUtils.hasText(arg)) {
            adapterExecutor.replyText(ctx.getInbound(), ChannelReplyTemplates.bareTaskSeqUsageHint(targetTask));
            return;
        }
        AgentModeEnum taskMode = AgentModeEnum.fromCode(targetTask.getMode()).orElse(AgentModeEnum.PPT);
        if (checkGroupLimitForMode(ctx, taskMode)) {
            executeContinueBranchTask(ctx, targetTask, arg);
        }
    }

    private void handleDirectChat(WindowContext ctx, String rawText) {
        if (checkGroupLimit(ctx, GroupLimitKind.CHAT)) {
            executeTrunkChat(ctx, ChannelRouteActionEnum.DIRECT_CHAT.resolvePrompt(rawText, ctx.attachmentFilenames()));
        }
    }

    private void dispatchNewBranchTask(WindowContext ctx, ChannelRouteDecision decision, AgentModeEnum mode) {
        String arg = decision.action().resolvePrompt(decision.argument(), ctx.attachmentFilenames());
        if (!StringUtils.hasText(arg)) {
            adapterExecutor.replyText(ctx.getInbound(), decision.action().getMissingArgHint());
            return;
        }
        if (checkGroupLimitForMode(ctx, mode)) {
            executeNewBranchTask(ctx, mode, arg);
        }
    }

    private boolean blockUnboundGroupAction(WindowContext ctx, ChannelRouteDecision decision) {
        ChannelRouteActionEnum action = decision.action();
        if (action == ChannelRouteActionEnum.NEW_CHAT && ChannelTaskManager.hasAnyOutlineDraft(ctx.getRecentTasks())) {
            adapterExecutor.replyText(ctx.getInbound(),
                    ChannelReplyTemplates.outlineProtectionForUnbound(ctx.isBoundAccountDisabled()));
            return true;
        }
        if (action == ChannelRouteActionEnum.CONTINUE_TASK) {
            ChannelTaskPO target = taskCoordinator.findTaskBySeq(
                    ctx.getWindow(), ctx.getRecentTasks(), decision.targetTaskSeq());
            if (target != null && ChannelTaskStatusEnum.OUTLINE_DRAFT.matches(target.getStatus())) {
                adapterExecutor.replyText(ctx.getInbound(),
                        ChannelReplyTemplates.outlineProtectionForUnbound(ctx.isBoundAccountDisabled()));
                return true;
            }
        }
        if (action.requiresBoundUserInGroup()) {
            adapterExecutor.replyText(ctx.getInbound(), ChannelReplyTemplates.groupUnboundPermissionDenied(
                    ctx.isBoundAccountDisabled(),
                    action.getGroupFeatureName(),
                    action.getGroupActionDesc(),
                    properties.getChannel().resolvePublicBaseUrl()));
            return true;
        }
        return false;
    }

    private void executeTrunkChat(WindowContext ctx, String userText) {
        ConversationDTO trunkConv = ensureTrunkConversation(ctx, userText);
        if (trunkConv == null || trunkConv.getId() == null) {
            adapterExecutor.replyText(ctx.getInbound(), "创建对话会话失败，请稍后重试。");
            return;
        }
        String tasksPrefix = ChannelContextFormatter.formatRecentTasksForTrunk(ctx.getRecentTasks());
        String activityPrefix = ChannelContextFormatter.formatRecentActivityForTrunk(ctx.getRecentEvents(), TRUNK_ACTIVITY_MAX_CHARS);
        String combinedLedgerPrefix = combinePromptPrefix(tasksPrefix, activityPrefix);
        String promptPrefix = combinePromptPrefix(combinedLedgerPrefix, ctx.speakerPromptPrefix());
        submitTurn(ctx, null, trunkConv, userText, promptPrefix);
    }

    private void executeNewBranchTask(WindowContext ctx, AgentModeEnum mode, String userPrompt) {
        String trunkContextPrefix = "";
        Long lastTrunkMsgId = 0L;
        if (ctx.getTrunkConv() != null && ctx.getTrunkConv().getId() != null) {
            Long trunkConvId = ctx.getTrunkConv().getId();
            List<ChatMessagePO> recentTrunkMsgs = turnPersistenceManager.listRecentMessages(
                    trunkConvId, TRUNK_INLINE_MESSAGES);
            trunkContextPrefix = ChannelContextFormatter.formatRecentTrunkContext(
                    recentTrunkMsgs, TRUNK_INLINE_MAX_CHARS);
            lastTrunkMsgId = turnPersistenceManager.findLatestMessageId(trunkConvId);
        }

        ConversationDTO branchConv = conversationService.createChannelConversation(
                CreateChannelConversationParam.builder()
                        .ownerUserId(ctx.getOwnerUserId())
                        .mode(mode)
                        .title(buildInitialTitle(userPrompt))
                        .sourceChannel(ctx.getInbound().getChannelType())
                        .sourceScope(ctx.getInbound().getChatScope())
                        .agentUserKey(ctx.resolveAgentUserKey())
                        .build());

        String initialSummary = "发起任务：" + compactInstruction(userPrompt);
        ChannelTaskPO task = channelTaskManager.insertTask(ChannelTaskCreateParam.builder()
                .channelType(ctx.getWindow().getChannelType())
                .appId(ctx.getWindow().getAppId())
                .chatScope(ctx.getWindow().getChatScope())
                .externalChatId(ctx.getWindow().getExternalChatId())
                .ownerUserId(ctx.getOwnerUserId())
                .creatorExternalUid(safePart(ctx.getInbound().getExternalUserId()))
                .creatorLabel(safePart(ctx.getSpeakerLabel()))
                .mode(mode.getCode())
                .conversationId(branchConv.getId())
                .title(buildInitialTitle(userPrompt))
                .status(ChannelTaskStatusEnum.RUNNING.getCode())
                .latestSummary(initialSummary)
                .lastTrunkMsgId(lastTrunkMsgId)
                .build());
        channelTaskManager.insertEventForTask(
                task, ChannelTaskEventTypeEnum.STARTED, ctx.senderLabelForTurn(), initialSummary);

        String combinedPrefix = combinePromptPrefix(trunkContextPrefix, ctx.speakerPromptPrefix());
        if (submitTurn(ctx, task, branchConv, userPrompt, combinedPrefix)) {
            adapterExecutor.replyText(ctx.getInbound(), ChannelReplyTemplates.heavyTaskAck(task, branchConv.getMode(), false));
        }
    }

    private void executeContinueBranchTask(WindowContext ctx, ChannelTaskPO task, String userPrompt) {
        ConversationDTO branchConv = taskCoordinator.findActiveBranchConversationOrArchive(
                ctx.getInbound(), ctx.getOwnerUserId(), task,
                "任务 #" + task.getTaskSeq() + " 关联的会话已在 Web 工作台被删除，已自动归档该任务卡。请发送 /ppt 或 /task 重新创建。");
        if (branchConv == null) {
            return;
        }

        String deltaPrefix = "";
        Long latestTrunkMsgId = null;
        if (ctx.getTrunkConv() != null && ctx.getTrunkConv().getId() != null) {
            Long trunkConvId = ctx.getTrunkConv().getId();
            Long afterMsgId = task.getLastTrunkMsgId() != null ? task.getLastTrunkMsgId() : 0L;
            List<ChatMessagePO> deltaMsgs = turnPersistenceManager.listMessagesAfterId(
                    MessageDeltaQueryParam.of(trunkConvId, afterMsgId, DELTA_MAX_MESSAGES));
            deltaPrefix = ChannelContextFormatter.formatRecentTrunkDelta(deltaMsgs, DELTA_MAX_CHARS);
            latestTrunkMsgId = turnPersistenceManager.findLatestMessageId(trunkConvId);
        }

        String continueSummary = "收到指令：" + compactInstruction(userPrompt);
        channelTaskManager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                .taskId(task.getId())
                .status(ChannelTaskStatusEnum.RUNNING.getCode())
                .latestSummary(continueSummary)
                .lastTrunkMsgId(latestTrunkMsgId)
                .build());
        channelTaskManager.insertEventForTask(
                task, ChannelTaskEventTypeEnum.CONTINUED, ctx.senderLabelForTurn(), continueSummary);

        String combinedPrefix = combinePromptPrefix(deltaPrefix, ctx.speakerPromptPrefix());
        if (submitTurn(ctx, task, branchConv, userPrompt, combinedPrefix)) {
            adapterExecutor.replyText(ctx.getInbound(), ChannelReplyTemplates.heavyTaskAck(task, branchConv.getMode(), true));
        }
    }

    private boolean submitTurn(
            WindowContext ctx,
            ChannelTaskPO task,
            ConversationDTO targetConv,
            String userPrompt,
            String promptPrefix) {
        List<Long> attachmentIds = ctx.getAttachments().stream().map(ArtifactUploadVO::getArtifactId).toList();
        InternalSubmitTurnParam turnParam = InternalSubmitTurnParam.builder()
                .userId(ctx.getOwnerUserId())
                .conversationId(targetConv.getId())
                .content(userPrompt)
                .promptPrefix(StringUtils.hasText(promptPrefix) ? promptPrefix : null)
                .senderLabel(ctx.senderLabelForTurn())
                .senderChannel(ctx.getInbound().getChannelType().getCode())
                .enableThinking(Boolean.TRUE)
                .enableWebSearch(Boolean.TRUE)
                .channelWindow(task == null ? ctx.getWindow() : null)
                .attachmentIds(!attachmentIds.isEmpty() ? attachmentIds : null)
                .completionCallback(result -> deliveryExecutor.deliver(ChannelDeliveryContext.builder()
                        .inbound(ctx.getInbound())
                        .group(ctx.isGroup())
                        .task(task)
                        .result(result)
                        .build()))
                .build();

        try {
            turnService.submitInternalTurn(turnParam);
            if (!attachmentIds.isEmpty()) {
                channelAttachmentManager.clearPending(ctx.getWindow(), ctx.getInbound().getExternalUserId());
            }
            return true;
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.TURN_ACTIVE_CONFLICT) {
                String busyMsg = (task != null && task.getTaskSeq() != null)
                        ? ("任务 #" + task.getTaskSeq() + " 仍在处理中，期间你仍可正常与我对话。")
                        : "当前任务仍在处理中，请稍候片刻。";
                adapterExecutor.replyText(ctx.getInbound(), busyMsg);
                return false;
            }
            if (be.getErrorCode() == ErrorCodeEnum.QUOTA_INSUFFICIENT) {
                String quotaMsg = "你的平台免费 Token 配额已用尽，可前往 Epsilon 设置中心（"
                        + properties.getChannel().resolvePublicBaseUrl()
                        + "）配置自有模型 API Key 后继续无限使用。";
                adapterExecutor.replyText(ctx.getInbound(), quotaMsg);
                return false;
            }
            log.warn("提交内部 IM 轮次失败：convId={}, code={}, msg={}",
                    targetConv.getId(), be.getErrorCode(), be.getMessage());
            adapterExecutor.replyText(ctx.getInbound(), be.getMessage() != null ? be.getMessage() : "提交任务失败，请稍后重试。");
            return false;
        }
    }

    private boolean resolveClarifyReplyIfPending(WindowContext ctx) {
        PendingClarifyState state = clarifyCache.remove(buildClarifyKey(ctx));
        if (state == null || state.getCandidateSeqs().isEmpty()) {
            return false;
        }

        String replyText = ctx.getInbound().getTextContent() != null ? ctx.getInbound().getTextContent().trim() : "";
        if (replyText.startsWith("/")) {
            return false;
        }

        Integer selectedSeq = ChannelRouter.matchClarifyCandidate(replyText, state.getCandidateSeqs(), ctx.getRecentTasks());
        if (selectedSeq == null) {
            return false;
        }

        ChannelTaskPO targetTask = taskCoordinator.findTaskBySeq(ctx.getWindow(), ctx.getRecentTasks(), selectedSeq);
        if (targetTask == null) {
            adapterExecutor.replyText(ctx.getInbound(), "未找到任务 #" + selectedSeq + "，请发送 /tasks 查看最新任务列表。");
            return true;
        }

        if (state.getOriginalAction() == ChannelRouteActionEnum.STOP_TASK) {
            stopChannelTask(ctx, targetTask);
            return true;
        }

        AgentModeEnum taskMode = AgentModeEnum.fromCode(targetTask.getMode()).orElse(AgentModeEnum.PPT);
        if (!checkGroupLimitForMode(ctx, taskMode)) {
            return true;
        }
        String originalPrompt = StringUtils.hasText(state.getOriginalText()) ? state.getOriginalText() : replyText;
        executeContinueBranchTask(ctx, targetTask, originalPrompt);
        return true;
    }

    private void handleClarifyDecision(WindowContext ctx, String originalText, ChannelRouteDecision decision) {
        List<Integer> candidates = decision.clarifyCandidates();
        if (candidates == null || candidates.size() < 2) {
            adapterExecutor.replyText(ctx.getInbound(), "请发送 /tasks 查看当前任务列表，并用 #编号 指明你要操作的任务。");
            return;
        }

        List<ChannelTaskPO> candidateTasks = new ArrayList<>();
        for (Integer seq : candidates) {
            ChannelTaskPO t = taskCoordinator.findTaskBySeq(ctx.getWindow(), ctx.getRecentTasks(), seq);
            if (t != null) {
                candidateTasks.add(t);
            }
        }
        if (candidateTasks.size() < 2) {
            adapterExecutor.replyText(ctx.getInbound(), "请发送 /tasks 查看当前任务列表，并用 #编号 指明你要操作的任务。");
            return;
        }

        ChannelRouteActionEnum originalAction = decision.clarifyAction() == ChannelRouteActionEnum.STOP_TASK
                ? ChannelRouteActionEnum.STOP_TASK
                : ChannelRouteActionEnum.CONTINUE_TASK;
        clarifyCache.put(
                buildClarifyKey(ctx),
                new PendingClarifyState(originalText, originalAction, candidates),
                CLARIFY_TTL_MS);
        adapterExecutor.replyText(ctx.getInbound(),
                ChannelReplyTemplates.clarifyOptions(decision.clarifyQuestion(), candidateTasks, CLARIFY_TTL_SECONDS));
    }

    private void handleStopTaskCommand(WindowContext ctx, Integer explicitSeq, String rawArg) {
        if (explicitSeq == null && StringUtils.hasText(rawArg)) {
            adapterExecutor.replyText(ctx.getInbound(), "参数格式有误，请发送 /stop（停止运行中的任务）或 /stop #编号。");
            return;
        }
        if (explicitSeq != null) {
            ChannelTaskPO explicitTask = taskCoordinator.findTaskBySeq(ctx.getWindow(), ctx.getRecentTasks(), explicitSeq);
            if (explicitTask == null) {
                adapterExecutor.replyText(ctx.getInbound(), "未找到编号为 #" + explicitSeq + " 的任务，请发送 /tasks 查看任务列表。");
                return;
            }
            stopChannelTask(ctx, explicitTask);
            return;
        }

        List<ChannelTaskPO> runningTasks = ctx.getRecentTasks().stream()
                .filter(t -> t != null && !Boolean.TRUE.equals(t.getArchived())
                        && ChannelTaskStatusEnum.RUNNING.matches(t.getStatus()))
                .toList();
        if (runningTasks.isEmpty()) {
            adapterExecutor.replyText(ctx.getInbound(), "当前没有正在运行中的任务。");
            return;
        }
        if (runningTasks.size() == 1) {
            stopChannelTask(ctx, runningTasks.get(0));
            return;
        }
        List<Integer> runningSeqs = runningTasks.stream()
                .map(ChannelTaskPO::getTaskSeq)
                .filter(s -> s != null && s > 0)
                .sorted()
                .toList();
        clarifyCache.put(
                buildClarifyKey(ctx),
                new PendingClarifyState("/stop", ChannelRouteActionEnum.STOP_TASK, runningSeqs),
                CLARIFY_TTL_MS);
        adapterExecutor.replyText(ctx.getInbound(), ChannelReplyTemplates.clarifyOptions(
                "当前有多个正在运行中的任务，请问你要停止哪一个？", runningTasks, CLARIFY_TTL_SECONDS));
    }

    private void stopChannelTask(WindowContext ctx, ChannelTaskPO targetTask) {
        boolean stoppedActive = false;
        try {
            stoppedActive = turnService.stopActiveTurnByConversation(
                    ctx.getOwnerUserId(), targetTask.getConversationId());
        } catch (BusinessException be) {
            log.warn("停止任务活跃轮次返回业务异常（将继续收敛任务状态）：taskSeq={}, convId={}, error={}",
                    targetTask.getTaskSeq(), targetTask.getConversationId(), be.getMessage());
        }
        boolean wasRunning = ChannelTaskStatusEnum.RUNNING.matches(targetTask.getStatus());
        if (stoppedActive || wasRunning) {
            channelTaskManager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                    .taskId(targetTask.getId())
                    .status(ChannelTaskStatusEnum.STOPPED.getCode())
                    .latestSummary("已手动停止任务")
                    .build());
            channelTaskManager.insertEventForTask(
                    targetTask, ChannelTaskEventTypeEnum.STOPPED, ctx.senderLabelForTurn(), "已手动停止任务");
        }
        String title = ChannelReplyTemplates.resolveTaskDisplayTitle(targetTask, null, "未命名任务");
        log.info("IM 手动停止任务处理完成：channel={}, taskSeq={}, convId={}, stoppedActive={}, wasRunning={}",
                ctx.getWindow().getChannelType(), targetTask.getTaskSeq(), targetTask.getConversationId(),
                stoppedActive, wasRunning);
        if (stoppedActive) {
            adapterExecutor.replyText(ctx.getInbound(), "已停止任务 #" + targetTask.getTaskSeq() + "《" + title + "》并释放后台资源。");
        } else if (wasRunning) {
            adapterExecutor.replyText(ctx.getInbound(), "任务 #" + targetTask.getTaskSeq() + "《" + title + "》已无活跃进程，已将其状态收敛为「已停止」。");
        } else {
            adapterExecutor.replyText(ctx.getInbound(), "任务 #" + targetTask.getTaskSeq() + "《" + title + "》当前未在运行中。");
        }
    }

    private void loadOrHealTrunkState(WindowContext ctx) {
        ChannelConversationBindingPO binding = channelBindingManager.findChatBinding(ChannelChatBindingParam.builder()
                .channelType(ctx.getWindow().getChannelType())
                .appId(ctx.getWindow().getAppId())
                .chatScope(ctx.getWindow().getChatScope())
                .externalChatId(ctx.getWindow().getExternalChatId())
                .build());
        if (binding == null || binding.getTrunkConversationId() == null) {
            ctx.setTrunkBinding(binding);
            ctx.setTrunkConv(null);
            return;
        }

        try {
            ConversationDTO trunk = conversationService.findOwnedConversation(
                    ctx.getOwnerUserId(), binding.getTrunkConversationId());
            ctx.setTrunkBinding(binding);
            ctx.setTrunkConv(trunk);
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.NOT_FOUND || be.getErrorCode() == ErrorCodeEnum.FORBIDDEN) {
                log.info("检测到 IM 常驻主干会话悬挂指针（已在 Web 端删除或换主），自动清理自愈：bindingId={}, convId={}",
                        binding.getId(), binding.getTrunkConversationId());
                channelBindingManager.clearTrunkConversation(binding.getId());
                ctx.setTrunkBinding(binding);
                ctx.setTrunkConv(null);
                return;
            }
            throw be;
        }
    }

    private ConversationDTO ensureTrunkConversation(WindowContext ctx, String initialTopic) {
        if (ctx.getTrunkConv() != null) {
            return ctx.getTrunkConv();
        }
        ConversationDTO created = conversationService.createChannelConversation(
                CreateChannelConversationParam.builder()
                        .ownerUserId(ctx.getOwnerUserId())
                        .mode(AgentModeEnum.CHAT)
                        .title(buildInitialTitle(initialTopic))
                        .sourceChannel(ctx.getInbound().getChannelType())
                        .sourceScope(ctx.getInbound().getChatScope())
                        .agentUserKey(ctx.resolveAgentUserKey())
                        .build());
        if (created == null || created.getId() == null) {
            return null;
        }
        channelBindingManager.upsertTrunkBinding(ChannelChatBindingParam.builder()
                .channelType(ctx.getWindow().getChannelType())
                .appId(ctx.getWindow().getAppId())
                .chatScope(ctx.getWindow().getChatScope())
                .externalChatId(ctx.getWindow().getExternalChatId())
                .ownerUserId(ctx.getOwnerUserId())
                .trunkConversationId(created.getId())
                .build());
        ctx.setTrunkConv(created);
        return created;
    }

    private void handleBindCommand(ChannelInboundMessageDTO inbound, String codeArg) {
        ChannelChatScopeEnum scope = inbound.getChatScope();
        if (!StringUtils.hasText(codeArg)) {
            adapterExecutor.replyText(inbound,
                    "请在 /bind 后附上 8 位绑定码，例如：/bind A7K9P2M4\n"
                            + "获取方式：登录 " + properties.getChannel().resolvePublicBaseUrl()
                            + " → 个人中心 → 账号安全 → 生成绑定码。");
            return;
        }

        String identityScope = resolveBindIdentityScope(inbound.getChannelType(), scope);
        String extGroupId = ChannelIdentityScopeEnum.GROUP_MEMBER.getCode().equals(identityScope)
                ? safePart(inbound.getExternalGroupId())
                : "";

        try {
            ChannelBindConsumeResultDTO res = channelBindService.bindByCode(ChannelBindByCodeParam.builder()
                    .code(codeArg.trim())
                    .channelType(inbound.getChannelType().getCode())
                    .appId(inbound.getAppId())
                    .identityScope(identityScope)
                    .externalGroupId(extGroupId)
                    .externalUserId(inbound.getExternalUserId())
                    .unionId(inbound.getUnionId())
                    .externalNickname(inbound.getExternalNickname())
                    .build());
            adapterExecutor.replyText(inbound, ChannelReplyTemplates.bindSuccess(scope, res));
        } catch (BusinessException be) {
            adapterExecutor.replyText(inbound,
                    be.getMessage() != null ? be.getMessage() : "绑定码无效或已过期，请重新获取。");
        }
    }

    private boolean tryAcquireEventDedup(String channelCode, String eventId) {
        if (!StringUtils.hasText(eventId)) {
            return true;
        }
        String key = safePart(channelCode) + ":" + eventId.trim();
        return eventDedupCache.putIfAbsent(key, Boolean.TRUE, EVENT_DEDUP_TTL_MS);
    }

    private boolean checkGroupLimitForMode(WindowContext ctx, AgentModeEnum mode) {
        if (mode == AgentModeEnum.PPT) {
            return checkGroupLimit(ctx, GroupLimitKind.PPT);
        }
        if (mode == AgentModeEnum.TASK) {
            return checkGroupLimit(ctx, GroupLimitKind.TASK);
        }
        return true;
    }

    private boolean checkGroupLimit(WindowContext ctx, GroupLimitKind kind) {
        if (!ctx.isGroup()) {
            return true;
        }
        if (checkAndIncrementGroupLimit(kind, ctx.getWindow().getChannelType(), ctx.getWindow().getExternalChatId())) {
            return true;
        }
        adapterExecutor.replyText(ctx.getInbound(), kind.exceededReply);
        return false;
    }

    private boolean checkAndIncrementGroupLimit(GroupLimitKind kind, String channelCode, String groupId) {
        int limit = switch (kind) {
            case PPT -> properties.getChannel().getGroupHourlyPptLimit();
            case TASK -> properties.getChannel().getGroupHourlyTaskLimit();
            case CHAT -> properties.getChannel().getGroupHourlyChatLimit();
        };
        if (limit <= 0) {
            return true;
        }
        String key = RedisKeyConstant.buildChannelGroupLimitKey(
                LocalDateTime.now().format(HOUR_BUCKET_FORMATTER), safePart(channelCode), safePart(groupId));
        try {
            Long count = cacheService.hIncrement(key, kind.field, 1L, Duration.ofHours(GROUP_LIMIT_TTL_HOURS));
            return count == null || count <= limit;
        } catch (Exception e) {
            log.warn("IM 群聊小时限流 Redis 异常（降级放行）：key={}, field={}, error={}", key, kind.field, e.getMessage());
            return true;
        }
    }

    private List<ChatMessagePO> loadRecentTrunkMessagesForRouter(ConversationDTO trunkConv) {
        if (trunkConv == null || trunkConv.getId() == null) {
            return List.of();
        }
        return turnPersistenceManager.listRecentMessages(trunkConv.getId(), ROUTER_TRUNK_CONTEXT_CAP);
    }

    private UserPO resolveActiveUserOrNull(Long userId) {
        if (userId == null || userId <= 0L) {
            return null;
        }
        try {
            return userAccountManager.findActiveUserById(userId);
        } catch (BusinessException e) {
            return null;
        }
    }

    private static String buildClarifyKey(WindowContext ctx) {
        return String.join(":",
                safePart(ctx.getWindow().getChannelType()),
                safePart(ctx.getWindow().getAppId()),
                safePart(ctx.getWindow().getChatScope()),
                safePart(ctx.getWindow().getExternalChatId()),
                safePart(ctx.getInbound().getExternalUserId()));
    }

    private static String combinePromptPrefix(String contextBlock, String speakerPrefix) {
        String ctxPart = contextBlock != null ? contextBlock : "";
        String spkPart = speakerPrefix != null ? speakerPrefix : "";
        if (ctxPart.isEmpty()) {
            return spkPart;
        }
        if (spkPart.isEmpty()) {
            return ctxPart;
        }
        return ctxPart + spkPart;
    }

    private static String resolveBindIdentityScope(ChannelTypeEnum channelType, ChannelChatScopeEnum chatScope) {
        if (channelType == ChannelTypeEnum.QQ_BOT) {
            return chatScope == ChannelChatScopeEnum.GROUP
                    ? ChannelIdentityScopeEnum.GROUP_MEMBER.getCode()
                    : ChannelIdentityScopeEnum.DM.getCode();
        }
        return ChannelIdentityScopeEnum.UNIFIED.getCode();
    }

    private String resolveEffectiveAppId(ChannelInboundMessageDTO inbound) {
        if (StringUtils.hasText(inbound.getAppId())) {
            return inbound.getAppId().trim();
        }
        return properties.getChannel().resolveAppId(inbound.getChannelType());
    }

    private static String buildInitialTitle(String rawTopic) {
        if (!StringUtils.hasText(rawTopic)) {
            return ChatConstant.DEFAULT_CONVERSATION_TITLE;
        }
        String cleaned = GroupSpeakerLabelUtils.stripLeadingSpeakerPrefix(rawTopic)
                .replaceAll("\\s+", " ")
                .trim();
        if (cleaned.isEmpty()) {
            return ChatConstant.DEFAULT_CONVERSATION_TITLE;
        }
        return cleaned.length() > ChatConstant.AUTO_TITLE_SNIPPET_LENGTH
                ? cleaned.substring(0, ChatConstant.AUTO_TITLE_SNIPPET_LENGTH)
                : cleaned;
    }

    private List<ChannelTaskEventPO> loadRecentWindowEvents(
            ChannelTaskWindowParam window, List<ChannelTaskPO> recentTasks) {
        if (recentTasks == null || recentTasks.isEmpty()) {
            return List.of();
        }
        List<Long> taskIds = recentTasks.stream()
                .filter(t -> t != null && t.getId() != null && !Boolean.TRUE.equals(t.getArchived()))
                .map(ChannelTaskPO::getId)
                .toList();
        if (taskIds.isEmpty()) {
            return List.of();
        }
        return channelTaskManager.listRecentWindowEvents(window, taskIds, MAX_RECENT_ACTIVITY_EVENTS);
    }

    private static String compactInstruction(String rawInstruction) {
        if (!StringUtils.hasText(rawInstruction)) {
            return "";
        }
        String singleLine = GroupSpeakerLabelUtils.stripLeadingSpeakerPrefix(rawInstruction)
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replaceAll("\\s+", " ")
                .trim();
        if (singleLine.length() <= TASK_INSTRUCTION_SUMMARY_MAX_CHARS) {
            return singleLine;
        }
        return singleLine.substring(0, TASK_INSTRUCTION_SUMMARY_MAX_CHARS - 1) + "…";
    }

    private static String safePart(String raw) {
        return raw != null ? raw.trim() : "";
    }
}
