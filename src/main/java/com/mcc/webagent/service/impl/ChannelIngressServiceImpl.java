package com.mcc.webagent.service.impl;

import com.mcc.webagent.channel.router.ChannelRouteDecision;
import com.mcc.webagent.channel.router.ChannelRouter;
import com.mcc.webagent.channel.util.ChannelContextFormatter;
import com.mcc.webagent.channel.util.ChannelReplySender;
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
import com.mcc.webagent.common.util.ExpiringCache;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelBindingManager;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.dto.ChannelInboundAttachmentDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.param.ChannelAttachmentDownloadParam;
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
import com.mcc.webagent.service.ArtifactService;
import com.mcc.webagent.service.ChannelBindService;
import com.mcc.webagent.cache.CacheService;
import com.mcc.webagent.service.ChannelIngressService;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.TurnService;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import com.mcc.webagent.strategy.channel.delivery.ChannelDeliveryContext;
import com.mcc.webagent.strategy.channel.delivery.ChannelDeliveryExecutor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.experimental.Accessors;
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
    private final ArtifactService artifactService;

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

    private record PendingClarifyState(
            String originalText,
            ChannelRouteActionEnum originalAction,
            List<Integer> candidateSeqs) {
    }

    /**
     * 单条入站消息的扁平窗口上下文（Lombok {@code @Getter/@Setter + fluent} 零样板 getter）。
     */
    @Getter
    @Accessors(fluent = true)
    @RequiredArgsConstructor
    private static final class WindowContext {
        private final ChannelAdapterStrategy adapter;
        private final ChannelInboundMessageDTO inbound;
        private final ChannelChatScopeEnum scope;
        private final ChannelTaskWindowParam window;
        private final Long ownerUserId;
        private final String agentUserKey;
        private final boolean boundUser;
        private final boolean boundAccountDisabled;
        private final String speakerLabel;

        @Setter private ChannelConversationBindingPO trunkBinding;
        @Setter private ConversationDTO trunkConv;
        @Setter private List<ChannelTaskPO> recentTasks = List.of();
        @Setter private List<ChannelTaskPO> enrichedTasks = List.of();
        @Setter private List<ChannelTaskEventPO> recentEvents = List.of();
        @Setter private List<Long> attachmentIds = List.of();
        @Setter private List<String> attachmentFilenames = List.of();

        String appId() { return window.getAppId(); }
        String bindingChatId() { return window.getExternalChatId(); }
        boolean isGroup() { return scope == ChannelChatScopeEnum.GROUP; }

        String speakerPromptPrefix() {
            return isGroup() && StringUtils.hasText(speakerLabel)
                    ? GroupSpeakerLabelUtils.buildPromptPrefix(speakerLabel)
                    : "";
        }

        String senderLabelForTurn() {
            return isGroup() ? speakerLabel : null;
        }

        void reply(String text) {
            ChannelReplySender.safeReplyText(adapter, inbound, text);
        }
    }

    @Override
    public void handleInbound(ChannelInboundMessageDTO inbound) {
        if (inbound == null || inbound.getChannelType() == null || !inbound.getChannelType().isImChannel()) {
            return;
        }
        ChannelAdapterStrategy adapter = adapterExecutor.findStrategy(inbound.getChannelType()).orElse(null);
        if (adapter == null || !properties.getChannel().isChannelEnabled(inbound.getChannelType())) {
            log.debug("忽略未注册或未启用的 IM 渠道消息：channel={}", inbound.getChannelType());
            return;
        }
        if (!tryAcquireEventDedup(inbound.getChannelType().getCode(), inbound.getEventId())) {
            log.debug("忽略重复 IM 入站事件：channel={}, eventId={}",
                    inbound.getChannelType().getCode(), inbound.getEventId());
            return;
        }
        if (inbound.isUnsupportedMessageType()) {
            ChannelReplySender.safeReplyText(adapter, inbound, "当前支持文字、常见文件与图片消息，暂不支持语音/卡片类型（回复 /help 查看帮助）。");
            return;
        }

        String appId = resolveEffectiveAppId(inbound);
        String bindingChatId = inbound.resolveBindingChatId();
        ChannelChatScopeEnum scope = inbound.getChatScope() != null ? inbound.getChatScope() : ChannelChatScopeEnum.DM;
        try {
            processInbound(adapter, inbound, appId, bindingChatId, scope);
        } catch (Exception e) {
            log.error("处理 IM 入站消息未捕获异常：channel={}, scope={}, eventId={}, error={}",
                    inbound.getChannelType().getCode(), scope.getCode(), inbound.getEventId(), e.getMessage(), e);
            ChannelReplySender.safeReplyText(adapter, inbound, "服务暂时开小差了，请稍后重试。");
        }
    }

    private void processInbound(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            String bindingChatId,
            ChannelChatScopeEnum scope) {
        if (CollectionUtils.isEmpty(inbound.getAttachments())) {
            ChannelRouteDecision quick = channelRouter.parseQuickCommand(inbound.getTextContent());
            if (quick != null) {
                if (quick.action() == ChannelRouteActionEnum.BIND) {
                    handleBindCommand(adapter, inbound, appId, scope, quick.argument());
                } else {
                    ChannelReplySender.safeReplyText(adapter, inbound,
                            ChannelReplyTemplates.helpText(scope, properties.getChannel().resolvePublicBaseUrl()));
                }
                return;
            }
        }

        WindowContext ctx = scope == ChannelChatScopeEnum.GROUP
                ? resolveGroupContext(adapter, inbound, appId, bindingChatId)
                : resolveDmContext(adapter, inbound, appId, bindingChatId);
        if (ctx != null) {
            orchestrateWindowMessage(ctx);
        }
    }

    private WindowContext resolveDmContext(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            String bindingChatId) {
        String identityScope = resolveBindIdentityScope(inbound.getChannelType(), ChannelChatScopeEnum.DM);
        ChannelUserIdentityPO identity = channelBindingManager.findActiveIdentity(ChannelIdentityQueryParam.builder()
                .channelType(inbound.getChannelType().getCode())
                .appId(appId)
                .identityScope(identityScope)
                .externalGroupId("")
                .externalUserId(inbound.getExternalUserId())
                .build());
        if (identity == null || identity.getUserId() == null) {
            ChannelReplySender.safeReplyText(adapter, inbound,
                    ChannelReplyTemplates.dmBindGuide(properties.getChannel().resolvePublicBaseUrl()));
            return null;
        }

        Long ownerUserId = identity.getUserId();
        UserPO activeOwner = resolveActiveUserOrNull(ownerUserId);
        if (activeOwner == null) {
            log.warn("拦截已停用或失效用户的 IM 私聊请求：channel={}, userId={}, extUserId={}",
                    inbound.getChannelType().getCode(), ownerUserId, inbound.getExternalUserId());
            ChannelReplySender.safeReplyText(adapter, inbound, "你的 Epsilon 账号当前已停用或不可用，请联系管理员处理。");
            return null;
        }

        ChannelTaskWindowParam window = ChannelTaskWindowParam.of(
                inbound.getChannelType().getCode(), appId, ChannelChatScopeEnum.DM.getCode(), bindingChatId);
        String creatorLabel = StringUtils.hasText(activeOwner.getNickname())
                ? activeOwner.getNickname().trim()
                : safePart(inbound.getExternalNickname());
        return new WindowContext(
                adapter, inbound, ChannelChatScopeEnum.DM,
                window, ownerUserId, String.valueOf(ownerUserId), true, false, creatorLabel);
    }

    private WindowContext resolveGroupContext(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            String bindingChatId) {
        Long groupBotUserId = properties.getChannel().getGroupBotUserId();
        if (groupBotUserId == null || groupBotUserId <= 0L) {
            log.error("IM 群聊未配置系统群服务账号 webagent.channel.group-bot-user-id");
            ChannelReplySender.safeReplyText(adapter, inbound, "群聊助手尚未完成服务账号配置，请联系管理员设置系统群服务账号。");
            return null;
        }
        try {
            userAccountManager.findActiveUserById(groupBotUserId);
        } catch (BusinessException be) {
            log.error("IM 群聊系统服务账号无效或已被禁用：groupBotUserId={}, error={}",
                    groupBotUserId, be.getMessage());
            ChannelReplySender.safeReplyText(adapter, inbound, "群聊助手服务账号暂不可用，请联系管理员检查配置。");
            return null;
        }

        ChannelUserIdentityPO boundIdentity = channelBindingManager.findActiveIdentityForGroup(
                ChannelIdentityQueryParam.builder()
                        .channelType(inbound.getChannelType().getCode())
                        .appId(appId)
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
                inbound.getChannelType().getCode(), appId, ChannelChatScopeEnum.GROUP.getCode(), bindingChatId);
        String agentUserKey = "group:" + inbound.getChannelType().getCode() + ":" + bindingChatId;
        return new WindowContext(
                adapter, inbound, ChannelChatScopeEnum.GROUP,
                window, groupBotUserId, agentUserKey, boundIdentity != null, boundAccountDisabled, speakerLabel);
    }

    private void orchestrateWindowMessage(WindowContext ctx) {
        loadOrHealTrunkState(ctx);
        List<ChannelTaskPO> recentTasks = channelTaskManager.listRecentActiveTasks(ctx.window(), MAX_RECENT_TASKS);
        ctx.recentTasks(recentTasks)
                .enrichedTasks(taskCoordinator.enrichTasksWithLiveProgress(recentTasks))
                .recentEvents(loadRecentWindowEvents(ctx.window(), recentTasks));

        boolean hasAttachments = !CollectionUtils.isEmpty(ctx.inbound().getAttachments());
        boolean unboundGroup = ctx.isGroup() && !ctx.boundUser();
        if (hasAttachments && unboundGroup) {
            ctx.reply(ChannelReplyTemplates.groupUnboundPermissionDenied(
                    ctx.boundAccountDisabled(),
                    "群聊文件上传处理",
                    "发送文件或图片处理任务",
                    properties.getChannel().resolvePublicBaseUrl()));
            return;
        }
        if (!unboundGroup && !hasAttachments && resolveClarifyReplyIfPending(ctx)) {
            return;
        }

        ingestInboundAttachments(ctx);
        if (hasAttachments && ctx.attachmentIds().isEmpty()
                && !StringUtils.hasText(ctx.inbound().getTextContent())) {
            return;
        }

        String rawText = ctx.inbound().getTextContent() != null ? ctx.inbound().getTextContent().trim() : "";
        boolean allowLlmRouter = !unboundGroup;
        List<ChatMessagePO> recentTrunkMsgs = (allowLlmRouter
                && properties.getChannel().getRouter().isEnabled()
                && !rawText.startsWith("/")
                && !rawText.startsWith("#")
                && !rawText.startsWith("＃"))
                ? loadRecentTrunkMessagesForRouter(ctx.trunkConv())
                : List.of();

        ChannelRouteDecision decision = channelRouter.route(ChannelRouteParam.builder()
                .rawText(rawText)
                .scope(ctx.scope())
                .allowLlmRouter(allowLlmRouter)
                .recentTasks(ctx.enrichedTasks())
                .recentTrunkMessages(recentTrunkMsgs)
                .recentEvents(ctx.recentEvents())
                .attachedFilenames(ctx.attachmentFilenames())
                .build());

        // 统一前置守卫：集中拦截未绑定/停用群友的受限动作，消除 switch 内 7 处重复权限分支
        if (unboundGroup && blockUnboundGroupAction(ctx, decision)) {
            return;
        }

        switch (decision.action()) {
            case BIND -> handleBindCommand(ctx.adapter(), ctx.inbound(), ctx.appId(), ctx.scope(), decision.argument());

            case HELP -> ctx.reply(ChannelReplyTemplates.helpText(
                    ctx.scope(), properties.getChannel().resolvePublicBaseUrl()));

            case LIST_TASKS -> ctx.reply(ChannelContextFormatter.formatTaskListForUser(ctx.enrichedTasks()));

            case NEW_CHAT -> {
                clarifyCache.remove(buildClarifyKey(ctx));
                resetWindowTrunkAndTasks(ctx);
            }

            case START_PPT -> {
                String arg = StringUtils.hasText(decision.argument())
                        ? decision.argument()
                        : (!ctx.attachmentFilenames().isEmpty() ? "请根据上传的参考文档生成演示文稿" : "");
                if (!StringUtils.hasText(arg)) {
                    ctx.reply("请在 /ppt 后附上演示主题，例如：/ppt 2026 年度工作总结");
                    return;
                }
                if (checkGroupLimitForMode(ctx, AgentModeEnum.PPT)) {
                    executeNewBranchTask(ctx, AgentModeEnum.PPT, arg);
                }
            }

            case START_TASK -> {
                String arg = StringUtils.hasText(decision.argument())
                        ? decision.argument()
                        : (!ctx.attachmentFilenames().isEmpty()
                                ? "请帮我分析处理刚上传的文件：" + String.join("、", ctx.attachmentFilenames()) : "");
                if (!StringUtils.hasText(arg)) {
                    ctx.reply("请在 /task 后附上任务需求，例如：/task 做一个极简咖啡店官网，或分析数据并生成图表");
                    return;
                }
                if (checkGroupLimitForMode(ctx, AgentModeEnum.TASK)) {
                    executeNewBranchTask(ctx, AgentModeEnum.TASK, arg);
                }
            }

            case CONTINUE_TASK -> {
                ChannelTaskPO targetTask = taskCoordinator.findTaskBySeq(
                        ctx.window(), ctx.recentTasks(), decision.targetTaskSeq());
                if (targetTask == null) {
                    if (checkGroupLimit(ctx, GroupLimitKind.CHAT)) {
                        executeTrunkChat(ctx, rawText);
                    }
                    return;
                }
                String arg = StringUtils.hasText(decision.argument())
                        ? decision.argument()
                        : (!ctx.attachmentFilenames().isEmpty()
                                ? "请结合新上传的文件继续处理：" + String.join("、", ctx.attachmentFilenames()) : "");
                if (!StringUtils.hasText(arg)) {
                    ctx.reply(ChannelReplyTemplates.bareTaskSeqUsageHint(targetTask));
                    return;
                }
                AgentModeEnum taskMode = AgentModeEnum.fromCode(targetTask.getMode()).orElse(AgentModeEnum.PPT);
                if (checkGroupLimitForMode(ctx, taskMode)) {
                    executeContinueBranchTask(ctx, targetTask, arg);
                }
            }

            case PUBLISH_WEB_APP -> taskCoordinator.handlePublishWebAppCommand(
                    ctx.adapter(), ctx.inbound(), ctx.window(), ctx.isGroup(),
                    ctx.ownerUserId(), ctx.recentTasks(), decision.targetTaskSeq(), decision.argument());

            case STOP_TASK -> handleStopTaskCommand(ctx, decision.targetTaskSeq(), decision.argument());

            case CLARIFY -> handleClarifyDecision(ctx, rawText, decision);

            case DIRECT_CHAT -> {
                if (unboundGroup && !properties.getChannel().isAllowUnboundGroupChat()) {
                    ctx.reply("当前群聊需先绑定 Epsilon 账号才可对话，请登录 "
                            + properties.getChannel().resolvePublicBaseUrl()
                            + " 获取绑定码后回复 /bind <绑定码>。");
                    return;
                }
                if (checkGroupLimit(ctx, GroupLimitKind.CHAT)) {
                    executeTrunkChat(ctx, rawText);
                }
            }
        }
    }

    private boolean blockUnboundGroupAction(WindowContext ctx, ChannelRouteDecision decision) {
        ChannelRouteActionEnum action = decision.action();
        if (action == ChannelRouteActionEnum.NEW_CHAT && ChannelTaskManager.hasAnyOutlineDraft(ctx.recentTasks())) {
            ctx.reply(ChannelReplyTemplates.outlineProtectionForUnbound(ctx.boundAccountDisabled()));
            return true;
        }
        if (action == ChannelRouteActionEnum.CONTINUE_TASK) {
            ChannelTaskPO target = taskCoordinator.findTaskBySeq(ctx.window(), ctx.recentTasks(), decision.targetTaskSeq());
            if (target != null && ChannelTaskStatusEnum.OUTLINE_DRAFT.matches(target.getStatus())) {
                ctx.reply(ChannelReplyTemplates.outlineProtectionForUnbound(ctx.boundAccountDisabled()));
                return true;
            }
        }
        if (action.requiresBoundUserInGroup()) {
            ctx.reply(ChannelReplyTemplates.groupUnboundPermissionDenied(
                    ctx.boundAccountDisabled(),
                    action.getGroupFeatureName(),
                    action.getGroupActionDesc(),
                    properties.getChannel().resolvePublicBaseUrl()));
            return true;
        }
        return false;
    }

    private void ingestInboundAttachments(WindowContext ctx) {
        if (CollectionUtils.isEmpty(ctx.inbound().getAttachments())) {
            return;
        }
        List<Long> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        long maxBytes = FileSceneEnum.ATTACHMENT.getMaxSizeBytes();
        for (ChannelInboundAttachmentDTO att : ctx.inbound().getAttachments()) {
            try {
                byte[] bytes = ctx.adapter().downloadInboundAttachment(ChannelAttachmentDownloadParam.builder()
                        .messageId(ctx.inbound().getMessageId())
                        .attachment(att)
                        .maxBytes(maxBytes)
                        .build());
                ArtifactUploadVO uploaded = artifactService.uploadAttachmentBytes(
                        ctx.ownerUserId(), null, att.getFilename(), att.getContentType(), bytes);
                ids.add(uploaded.getArtifactId());
                names.add(uploaded.getFilename());
            } catch (BusinessException be) {
                log.warn("IM 附件入库被拒绝：filename={}, error={}", att.getFilename(), be.getMessage());
                ctx.reply("附件「" + att.getFilename() + "」暂无法处理：" + be.getMessage());
            } catch (Exception e) {
                log.warn("下载或归档 IM 附件异常：filename={}, error={}", att.getFilename(), e.getMessage());
                ctx.reply("附件「" + att.getFilename() + "」下载失败，请稍后重试。");
            }
        }
        ctx.attachmentIds(List.copyOf(ids)).attachmentFilenames(List.copyOf(names));
    }

    private void executeTrunkChat(WindowContext ctx, String userText) {
        ConversationDTO trunkConv = ensureTrunkConversation(ctx, userText);
        if (trunkConv == null || trunkConv.getId() == null) {
            ctx.reply("创建对话会话失败，请稍后重试。");
            return;
        }
        String tasksPrefix = ChannelContextFormatter.formatRecentTasksForTrunk(ctx.enrichedTasks());
        String activityPrefix = ChannelContextFormatter.formatRecentActivityForTrunk(ctx.recentEvents(), TRUNK_ACTIVITY_MAX_CHARS);
        String combinedLedgerPrefix = combinePromptPrefix(tasksPrefix, activityPrefix);
        String promptPrefix = combinePromptPrefix(combinedLedgerPrefix, ctx.speakerPromptPrefix());
        submitTurn(ctx, null, trunkConv, userText, promptPrefix);
    }

    private void executeNewBranchTask(WindowContext ctx, AgentModeEnum mode, String userPrompt) {
        String trunkContextPrefix = "";
        Long lastTrunkMsgId = 0L;
        if (ctx.trunkConv() != null && ctx.trunkConv().getId() != null) {
            Long trunkConvId = ctx.trunkConv().getId();
            List<ChatMessagePO> recentTrunkMsgs = turnPersistenceManager.listRecentMessages(
                    trunkConvId, TRUNK_INLINE_MESSAGES);
            trunkContextPrefix = ChannelContextFormatter.formatRecentTrunkContext(
                    recentTrunkMsgs, TRUNK_INLINE_MAX_CHARS);
            lastTrunkMsgId = turnPersistenceManager.findLatestMessageId(trunkConvId);
        }

        ConversationDTO branchConv = conversationService.createChannelConversation(
                CreateChannelConversationParam.builder()
                        .ownerUserId(ctx.ownerUserId())
                        .mode(mode)
                        .title(buildInitialTitle(userPrompt))
                        .sourceChannel(ctx.inbound().getChannelType())
                        .sourceScope(ctx.scope())
                        .agentUserKey(ctx.agentUserKey())
                        .build());

        String initialSummary = "发起任务：" + compactInstruction(userPrompt);
        ChannelTaskPO task = channelTaskManager.insertTask(ChannelTaskCreateParam.builder()
                .channelType(ctx.window().getChannelType())
                .appId(ctx.window().getAppId())
                .chatScope(ctx.window().getChatScope())
                .externalChatId(ctx.window().getExternalChatId())
                .ownerUserId(ctx.ownerUserId())
                .creatorExternalUid(safePart(ctx.inbound().getExternalUserId()))
                .creatorLabel(safePart(ctx.speakerLabel()))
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
            ctx.reply(ChannelReplyTemplates.heavyTaskAck(task, branchConv.getMode(), false));
        }
    }

    private void executeContinueBranchTask(WindowContext ctx, ChannelTaskPO task, String userPrompt) {
        ConversationDTO branchConv = taskCoordinator.findActiveBranchConversationOrArchive(
                ctx.adapter(), ctx.inbound(), ctx.ownerUserId(), task,
                "任务 #" + task.getTaskSeq() + " 关联的会话已在 Web 工作台被删除，已自动归档该任务卡。请发送 /ppt 或 /task 重新创建。");
        if (branchConv == null) {
            return;
        }

        String deltaPrefix = "";
        Long latestTrunkMsgId = null;
        if (ctx.trunkConv() != null && ctx.trunkConv().getId() != null) {
            Long trunkConvId = ctx.trunkConv().getId();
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
            ctx.reply(ChannelReplyTemplates.heavyTaskAck(task, branchConv.getMode(), true));
        }
    }

    private boolean submitTurn(
            WindowContext ctx,
            ChannelTaskPO task,
            ConversationDTO targetConv,
            String userPrompt,
            String promptPrefix) {
        List<Long> attachmentIds = ctx.attachmentIds();
        InternalSubmitTurnParam turnParam = InternalSubmitTurnParam.builder()
                .userId(ctx.ownerUserId())
                .conversationId(targetConv.getId())
                .content(userPrompt)
                .promptPrefix(StringUtils.hasText(promptPrefix) ? promptPrefix : null)
                .senderLabel(ctx.senderLabelForTurn())
                .senderChannel(ctx.inbound().getChannelType().getCode())
                .enableThinking(Boolean.TRUE)
                .enableWebSearch(Boolean.TRUE)
                .channelWindow(task == null ? ctx.window() : null)
                .attachmentIds(!attachmentIds.isEmpty() ? attachmentIds : null)
                .completionCallback(result -> deliveryExecutor.deliver(
                        new ChannelDeliveryContext(ctx.adapter(), ctx.inbound(), ctx.isGroup(), task, result)))
                .build();

        try {
            turnService.submitInternalTurn(turnParam);
            return true;
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.TURN_ACTIVE_CONFLICT) {
                String busyMsg = (task != null && task.getTaskSeq() != null)
                        ? ("任务 #" + task.getTaskSeq() + " 仍在处理中，期间你仍可正常与我对话。")
                        : "当前任务仍在处理中，请稍候片刻。";
                ctx.reply(busyMsg);
                return false;
            }
            log.warn("提交内部 IM 轮次失败：convId={}, code={}, msg={}",
                    targetConv.getId(), be.getErrorCode(), be.getMessage());
            ctx.reply(be.getMessage() != null ? be.getMessage() : "提交任务失败，请稍后重试。");
            return false;
        }
    }

    private boolean resolveClarifyReplyIfPending(WindowContext ctx) {
        PendingClarifyState state = clarifyCache.remove(buildClarifyKey(ctx));
        if (state == null || state.candidateSeqs().isEmpty()) {
            return false;
        }

        String replyText = ctx.inbound().getTextContent() != null ? ctx.inbound().getTextContent().trim() : "";
        if (replyText.startsWith("/")) {
            return false;
        }

        Integer selectedSeq = ChannelRouter.matchClarifyCandidate(replyText, state.candidateSeqs(), ctx.recentTasks());
        if (selectedSeq == null) {
            return false;
        }

        ChannelTaskPO targetTask = taskCoordinator.findTaskBySeq(ctx.window(), ctx.recentTasks(), selectedSeq);
        if (targetTask == null) {
            ctx.reply("未找到任务 #" + selectedSeq + "，请发送 /tasks 查看最新任务列表。");
            return true;
        }

        if (state.originalAction() == ChannelRouteActionEnum.PUBLISH_WEB_APP
                && AgentModeEnum.TASK.matches(targetTask.getMode())) {
            taskCoordinator.publishWebAppTask(
                    ctx.adapter(), ctx.inbound(), ctx.isGroup(), ctx.ownerUserId(), targetTask);
            return true;
        }
        if (state.originalAction() == ChannelRouteActionEnum.STOP_TASK) {
            stopChannelTask(ctx, targetTask);
            return true;
        }

        AgentModeEnum taskMode = AgentModeEnum.fromCode(targetTask.getMode()).orElse(AgentModeEnum.PPT);
        if (!checkGroupLimitForMode(ctx, taskMode)) {
            return true;
        }
        String originalPrompt = StringUtils.hasText(state.originalText()) ? state.originalText() : replyText;
        executeContinueBranchTask(ctx, targetTask, originalPrompt);
        return true;
    }

    private void handleClarifyDecision(WindowContext ctx, String originalText, ChannelRouteDecision decision) {
        List<Integer> candidates = decision.clarifyCandidates();
        if (candidates == null || candidates.size() < 2) {
            ctx.reply("请发送 /tasks 查看当前任务列表，并用 #编号 指明你要操作的任务。");
            return;
        }

        List<ChannelTaskPO> candidateTasks = new ArrayList<>();
        for (Integer seq : candidates) {
            ChannelTaskPO t = taskCoordinator.findTaskBySeq(ctx.window(), ctx.enrichedTasks(), seq);
            if (t != null) {
                candidateTasks.add(t);
            }
        }
        if (candidateTasks.size() < 2) {
            ctx.reply("请发送 /tasks 查看当前任务列表，并用 #编号 指明你要操作的任务。");
            return;
        }

        ChannelRouteActionEnum originalAction = (decision.clarifyAction() == ChannelRouteActionEnum.PUBLISH_WEB_APP
                || decision.clarifyAction() == ChannelRouteActionEnum.STOP_TASK)
                ? decision.clarifyAction()
                : ChannelRouteActionEnum.CONTINUE_TASK;
        clarifyCache.put(
                buildClarifyKey(ctx),
                new PendingClarifyState(originalText, originalAction, candidates),
                CLARIFY_TTL_MS);
        ctx.reply(ChannelReplyTemplates.clarifyOptions(decision.clarifyQuestion(), candidateTasks, CLARIFY_TTL_SECONDS));
    }

    private void handleStopTaskCommand(WindowContext ctx, Integer explicitSeq, String rawArg) {
        if (explicitSeq == null && StringUtils.hasText(rawArg)) {
            ctx.reply("参数格式有误，请发送 /stop（停止运行中的任务）或 /stop #编号。");
            return;
        }
        if (explicitSeq != null) {
            ChannelTaskPO explicitTask = taskCoordinator.findTaskBySeq(ctx.window(), ctx.recentTasks(), explicitSeq);
            if (explicitTask == null) {
                ctx.reply("未找到编号为 #" + explicitSeq + " 的任务，请发送 /tasks 查看任务列表。");
                return;
            }
            stopChannelTask(ctx, explicitTask);
            return;
        }

        List<ChannelTaskPO> runningTasks = ctx.recentTasks().stream()
                .filter(t -> t != null && !Boolean.TRUE.equals(t.getArchived())
                        && ChannelTaskStatusEnum.RUNNING.matches(t.getStatus()))
                .toList();
        if (runningTasks.isEmpty()) {
            ctx.reply("当前没有正在运行中的任务。");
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
        ctx.reply(ChannelReplyTemplates.clarifyOptions(
                "当前有多个正在运行中的任务，请问你要停止哪一个？", runningTasks, CLARIFY_TTL_SECONDS));
    }

    private void stopChannelTask(WindowContext ctx, ChannelTaskPO targetTask) {
        boolean stoppedActive = false;
        try {
            stoppedActive = turnService.stopActiveTurnByConversation(
                    ctx.ownerUserId(), targetTask.getConversationId());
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
                ctx.window().getChannelType(), targetTask.getTaskSeq(), targetTask.getConversationId(),
                stoppedActive, wasRunning);
        if (stoppedActive) {
            ctx.reply("已停止任务 #" + targetTask.getTaskSeq() + "《" + title + "》并释放后台资源。");
        } else if (wasRunning) {
            ctx.reply("任务 #" + targetTask.getTaskSeq() + "《" + title + "》已无活跃进程，已将其状态收敛为「已停止」。");
        } else {
            ctx.reply("任务 #" + targetTask.getTaskSeq() + "《" + title + "》当前未在运行中。");
        }
    }

    private void loadOrHealTrunkState(WindowContext ctx) {
        ChannelConversationBindingPO binding = channelBindingManager.findChatBinding(ChannelChatBindingParam.builder()
                .channelType(ctx.window().getChannelType())
                .appId(ctx.window().getAppId())
                .chatScope(ctx.window().getChatScope())
                .externalChatId(ctx.window().getExternalChatId())
                .build());
        if (binding == null || binding.getTrunkConversationId() == null) {
            ctx.trunkBinding(binding).trunkConv(null);
            return;
        }

        try {
            ConversationDTO trunk = conversationService.findOwnedConversation(
                    ctx.ownerUserId(), binding.getTrunkConversationId());
            ctx.trunkBinding(binding).trunkConv(trunk);
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.NOT_FOUND || be.getErrorCode() == ErrorCodeEnum.FORBIDDEN) {
                log.info("检测到 IM 常驻主干会话悬挂指针（已在 Web 端删除或换主），自动清理自愈：bindingId={}, convId={}",
                        binding.getId(), binding.getTrunkConversationId());
                channelBindingManager.clearTrunkConversation(binding.getId());
                ctx.trunkBinding(binding).trunkConv(null);
                return;
            }
            throw be;
        }
    }

    private ConversationDTO ensureTrunkConversation(WindowContext ctx, String initialTopic) {
        if (ctx.trunkConv() != null) {
            return ctx.trunkConv();
        }
        ConversationDTO created = conversationService.createChannelConversation(
                CreateChannelConversationParam.builder()
                        .ownerUserId(ctx.ownerUserId())
                        .mode(AgentModeEnum.CHAT)
                        .title(buildInitialTitle(initialTopic))
                        .sourceChannel(ctx.inbound().getChannelType())
                        .sourceScope(ctx.scope())
                        .agentUserKey(ctx.agentUserKey())
                        .build());
        if (created == null || created.getId() == null) {
            return null;
        }
        channelBindingManager.upsertTrunkBinding(ChannelChatBindingParam.builder()
                .channelType(ctx.window().getChannelType())
                .appId(ctx.window().getAppId())
                .chatScope(ctx.window().getChatScope())
                .externalChatId(ctx.window().getExternalChatId())
                .ownerUserId(ctx.ownerUserId())
                .trunkConversationId(created.getId())
                .build());
        ctx.trunkConv(created);
        return created;
    }

    private void resetWindowTrunkAndTasks(WindowContext ctx) {
        if (ctx.trunkBinding() != null && ctx.trunkBinding().getId() != null) {
            channelBindingManager.clearTrunkConversation(ctx.trunkBinding().getId());
        }
        channelTaskManager.archiveWindowTasks(ctx.window());
        ctx.reply("已开启新对话，请直接发送你的问题，或发送 /ppt <主题>、/task <需求>。");
    }

    private void handleBindCommand(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            ChannelChatScopeEnum scope,
            String codeArg) {
        if (!StringUtils.hasText(codeArg)) {
            ChannelReplySender.safeReplyText(adapter, inbound,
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
                    .appId(appId)
                    .identityScope(identityScope)
                    .externalGroupId(extGroupId)
                    .externalUserId(inbound.getExternalUserId())
                    .unionId(inbound.getUnionId())
                    .externalNickname(inbound.getExternalNickname())
                    .build());
            ChannelReplySender.safeReplyText(adapter, inbound, ChannelReplyTemplates.bindSuccess(scope, res));
        } catch (BusinessException be) {
            ChannelReplySender.safeReplyText(adapter, inbound,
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
        if (checkAndIncrementGroupLimit(kind, ctx.inbound().getChannelType().getCode(), ctx.bindingChatId())) {
            return true;
        }
        ctx.reply(kind.exceededReply);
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
                safePart(ctx.window().getChannelType()),
                safePart(ctx.window().getAppId()),
                safePart(ctx.window().getChatScope()),
                safePart(ctx.window().getExternalChatId()),
                safePart(ctx.inbound().getExternalUserId()));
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
