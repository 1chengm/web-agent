package com.mcc.webagent.service.impl;

import com.mcc.webagent.channel.guard.ChannelIngressGuard;
import com.mcc.webagent.channel.guard.ChannelIngressGuard.GroupLimitKind;
import com.mcc.webagent.channel.guard.ChannelIngressGuard.PendingClarifyState;
import com.mcc.webagent.channel.router.ChannelCommandDecision;
import com.mcc.webagent.channel.router.ChannelCommandRouter;
import com.mcc.webagent.channel.router.ChannelIntentDecision;
import com.mcc.webagent.channel.router.ChannelIntentRouter;
import com.mcc.webagent.channel.util.ChannelContextFormatter;
import com.mcc.webagent.channel.util.GroupSpeakerLabelUtils;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelCommandActionEnum;
import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelIntentActionEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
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
import com.mcc.webagent.model.param.ChannelIntentRouteParam;
import com.mcc.webagent.model.param.ChannelTaskCreateParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.param.CreateChannelConversationParam;
import com.mcc.webagent.model.param.InternalSubmitTurnParam;
import com.mcc.webagent.model.param.MessageDeltaQueryParam;
import com.mcc.webagent.model.po.ChannelConversationBindingPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.service.ChannelBindService;
import com.mcc.webagent.service.ChannelIngressService;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.TurnService;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * IM 多渠道 SuperAgent 主干-分支双轨入站编排总控服务（飞书 / QQ 机器人共用）：
 * <ol>
 *   <li>入站防护（委托 {@link ChannelIngressGuard}）：JVM 有界去重、非文本消息降级、64 分段窗口锁；</li>
 *   <li>身份鉴权：优先处理 {@code /bind} / {@code /help}，私聊强制绑定 / 群聊系统服务号与停用态校验；</li>
 *   <li>Fast / Slow 双层路由：未绑定/停用群友 0ms 直通主干；已绑定用户先匹配 120s CLARIFY 续接，
 *       再走 0ms Fast Path 与轻量非思考 {@link ChannelIntentRouter}；</li>
 *   <li>主干-分支编排：主干即时注入 {@code <recent_channel_tasks>}（{@code channel_task} 单一真相源），
 *       新建分支 Inline 注入主干原文，续接分支附带 {@code <recent_trunk_delta>}；交付与发布委托 {@link ChannelTaskDeliveryHelper}。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Service
@RequiredArgsConstructor
public class ChannelIngressServiceImpl implements ChannelIngressService {

    private static final Logger logger = LoggerFactory.getLogger(ChannelIngressServiceImpl.class);

    private static final int TRUNK_INLINE_MESSAGES = 10;
    private static final int TRUNK_INLINE_MAX_CHARS = 3000;
    private static final int DELTA_MAX_MESSAGES = 4;
    private static final int DELTA_MAX_CHARS = 1200;
    private static final int MAX_RECENT_TASKS = 5;
    private static final int OUTLINE_STICKY_MINUTES = 15;
    private static final int ROUTER_TRUNK_CONTEXT_CAP = 8;

    private final WebAgentProperties properties;
    private final ChannelAdapterExecutor adapterExecutor;
    private final ChannelCommandRouter commandRouter;
    private final ChannelIntentRouter channelIntentRouter;
    private final ChannelIngressGuard ingressGuard;
    private final ChannelTaskDeliveryHelper deliveryHelper;
    private final ChannelBindService channelBindService;
    private final ChannelBindingManager channelBindingManager;
    private final ChannelTaskManager channelTaskManager;
    private final UserAccountManager userAccountManager;
    private final ConversationService conversationService;
    private final TurnService turnService;
    private final TurnPersistenceManager turnPersistenceManager;

    private record WindowContext(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            String bindingChatId,
            ChannelChatScopeEnum scope,
            ChannelTaskWindowParam window,
            Long ownerUserId,
            String agentUserKey,
            boolean boundUser,
            boolean boundAccountDisabled,
            String speakerLabel) {

        boolean isGroup() {
            return scope == ChannelChatScopeEnum.GROUP;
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

    private record TrunkState(ChannelConversationBindingPO binding, ConversationDTO trunkConv) {
    }

    @Override
    public void handleInbound(ChannelInboundMessageDTO inbound) {
        if (inbound == null || inbound.getChannelType() == null || !inbound.getChannelType().isImChannel()) {
            return;
        }
        ChannelAdapterStrategy adapter = adapterExecutor.findStrategy(inbound.getChannelType()).orElse(null);
        if (adapter == null || !adapter.isEnabled()) {
            logger.debug("忽略未注册或未启用的 IM 渠道消息：channel={}", inbound.getChannelType());
            return;
        }
        if (!ingressGuard.tryAcquireEventDedup(inbound.getChannelType().getCode(), inbound.getEventId())) {
            logger.debug("忽略重复 IM 入站事件：channel={}, eventId={}",
                    inbound.getChannelType().getCode(), inbound.getEventId());
            return;
        }
        if (inbound.isUnsupportedMessageType()) {
            deliveryHelper.safeReplyText(adapter, inbound, "当前暂仅支持文字消息，请直接发送文字或指令（回复 /help 查看帮助）。");
            return;
        }

        String appId = resolveEffectiveAppId(inbound, adapter);
        String bindingChatId = inbound.resolveBindingChatId();
        ChannelChatScopeEnum scope = inbound.getChatScope() != null ? inbound.getChatScope() : ChannelChatScopeEnum.DM;
        String windowKey = ChannelIngressGuard.buildWindowKey(
                inbound.getChannelType().getCode(), appId, scope.getCode(), bindingChatId);

        boolean locked = ingressGuard.executeWithWindowLock(windowKey, () -> {
            try {
                processWithinChatLock(adapter, inbound, appId, bindingChatId, scope);
            } catch (Exception e) {
                logger.error("处理 IM 入站消息未捕获异常：channel={}, scope={}, eventId={}, error={}",
                        inbound.getChannelType().getCode(), scope.getCode(), inbound.getEventId(), e.getMessage(), e);
                deliveryHelper.safeReplyText(adapter, inbound, "服务暂时开小差了，请稍后重试。");
            }
        });
        if (!locked) {
            deliveryHelper.safeReplyText(adapter, inbound, "当前对话正在处理上一条消息，请稍候片刻再试。");
        }
    }

    private void processWithinChatLock(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            String bindingChatId,
            ChannelChatScopeEnum scope) {

        ChannelCommandDecision quickDecision = commandRouter.route(inbound.getTextContent());
        if (quickDecision.action() == ChannelCommandActionEnum.BIND) {
            handleBindCommand(adapter, inbound, appId, scope, quickDecision.argument());
            return;
        }
        if (quickDecision.action() == ChannelCommandActionEnum.HELP) {
            deliveryHelper.safeReplyText(adapter, inbound, deliveryHelper.buildHelpText(scope));
            return;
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
            deliveryHelper.replyDmBindGuide(adapter, inbound);
            return null;
        }

        Long ownerUserId = identity.getUserId();
        UserPO activeOwner = resolveActiveUserOrNull(ownerUserId);
        if (activeOwner == null) {
            logger.warn("拦截已停用或失效用户的 IM 私聊请求：channel={}, userId={}, extUserId={}",
                    inbound.getChannelType().getCode(), ownerUserId, inbound.getExternalUserId());
            deliveryHelper.safeReplyText(adapter, inbound, "你的 Epsilon 账号当前已停用或不可用，请联系管理员处理。");
            return null;
        }

        ChannelTaskWindowParam window = ChannelTaskWindowParam.of(
                inbound.getChannelType().getCode(), appId, ChannelChatScopeEnum.DM.getCode(), bindingChatId);
        String creatorLabel = StringUtils.hasText(activeOwner.getNickname())
                ? activeOwner.getNickname().trim()
                : safePart(inbound.getExternalNickname());
        return new WindowContext(
                adapter, inbound, appId, bindingChatId, ChannelChatScopeEnum.DM,
                window, ownerUserId, String.valueOf(ownerUserId), true, false, creatorLabel);
    }

    private WindowContext resolveGroupContext(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            String bindingChatId) {
        Long groupBotUserId = properties.getChannel().getGroupBotUserId();
        if (groupBotUserId == null || groupBotUserId <= 0L) {
            logger.error("IM 群聊未配置系统群服务账号 webagent.channel.group-bot-user-id");
            deliveryHelper.safeReplyText(adapter, inbound, "群聊助手尚未完成服务账号配置，请联系管理员设置系统群服务账号。");
            return null;
        }
        try {
            userAccountManager.findActiveUserById(groupBotUserId);
        } catch (BusinessException be) {
            logger.error("IM 群聊系统服务账号无效或已被禁用：groupBotUserId={}, error={}",
                    groupBotUserId, be.getMessage());
            deliveryHelper.safeReplyText(adapter, inbound, "群聊助手服务账号暂不可用，请联系管理员检查配置。");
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
                logger.warn("群聊发送者绑定的 Epsilon 账号已停用或不可用，降级撤销其绑定态：channel={}, userId={}, extUserId={}",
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
                adapter, inbound, appId, bindingChatId, ChannelChatScopeEnum.GROUP,
                window, groupBotUserId, agentUserKey, boundIdentity != null, boundAccountDisabled, speakerLabel);
    }

    private void orchestrateWindowMessage(WindowContext ctx) {
        TrunkState trunkState = loadOrHealTrunkState(ctx);
        List<ChannelTaskPO> recentTasks = channelTaskManager.listRecentActiveTasks(ctx.window(), MAX_RECENT_TASKS);

        if (ctx.isGroup() && !ctx.boundUser()) {
            handleUnboundGroupMessage(ctx, trunkState, recentTasks);
            return;
        }
        if (resolveClarifyReplyIfPending(ctx, trunkState, recentTasks)) {
            return;
        }
        routeBoundMessageWithFastAndSlowPath(ctx, trunkState, recentTasks);
    }

    private void handleUnboundGroupMessage(
            WindowContext ctx,
            TrunkState trunkState,
            List<ChannelTaskPO> recentTasks) {
        ChannelTaskPO uniqueOutlineTask =
                ChannelTaskManager.findUniqueRecentOutlineDraftTask(recentTasks, OUTLINE_STICKY_MINUTES);
        ChannelCommandDecision cmd = commandRouter.route(ctx.inbound().getTextContent(), uniqueOutlineTask != null);

        switch (cmd.action()) {
            case LIST_TASKS -> deliveryHelper.safeReplyText(
                    ctx.adapter(), ctx.inbound(), ChannelContextFormatter.formatTaskListForUser(recentTasks));

            case START_PPT -> deliveryHelper.replyGroupUnboundPermissionDenied(
                    ctx.adapter(), ctx.inbound(), ctx.boundAccountDisabled(), "群聊 /ppt 功能", "生成演示文稿");

            case START_WEB_APP -> deliveryHelper.replyGroupUnboundPermissionDenied(
                    ctx.adapter(), ctx.inbound(), ctx.boundAccountDisabled(), "群聊 /web 功能", "构建网页应用");

            case PUBLISH_WEB_APP -> deliveryHelper.replyGroupUnboundPermissionDenied(
                    ctx.adapter(), ctx.inbound(), ctx.boundAccountDisabled(), "群聊网页应用发布", "发布网页应用");

            case NEW_CHAT -> {
                if (ChannelTaskManager.hasAnyOutlineDraft(recentTasks)) {
                    deliveryHelper.replyOutlineProtectionForUnbound(
                            ctx.adapter(), ctx.inbound(), ctx.boundAccountDisabled());
                    return;
                }
                resetWindowTrunkAndTasks(ctx, trunkState);
            }

            case CONTINUE_PPT_OUTLINE -> deliveryHelper.replyOutlineProtectionForUnbound(
                    ctx.adapter(), ctx.inbound(), ctx.boundAccountDisabled());

            default -> {
                if (!properties.getChannel().isAllowUnboundGroupChat()) {
                    deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(),
                            "当前群聊需先绑定 Epsilon 账号才可对话，请登录 " + deliveryHelper.resolvePublicBaseUrl()
                                    + " 获取绑定码后回复 /bind <绑定码>。");
                    return;
                }
                if (checkGroupLimit(ctx, GroupLimitKind.CHAT)) {
                    executeTrunkChat(ctx, trunkState, recentTasks, cmd.rawText());
                }
            }
        }
    }

    private void routeBoundMessageWithFastAndSlowPath(
            WindowContext ctx,
            TrunkState trunkState,
            List<ChannelTaskPO> recentTasks) {

        ChannelTaskPO uniqueOutlineTask =
                ChannelTaskManager.findUniqueRecentOutlineDraftTask(recentTasks, OUTLINE_STICKY_MINUTES);
        ChannelCommandDecision cmd = commandRouter.route(ctx.inbound().getTextContent(), uniqueOutlineTask != null);

        switch (cmd.action()) {
            case NEW_CHAT -> {
                ingressGuard.clearClarifyState(buildClarifyKey(ctx));
                resetWindowTrunkAndTasks(ctx, trunkState);
                return;
            }
            case LIST_TASKS -> {
                deliveryHelper.safeReplyText(
                        ctx.adapter(), ctx.inbound(), ChannelContextFormatter.formatTaskListForUser(recentTasks));
                return;
            }
            case START_PPT -> {
                if (!StringUtils.hasText(cmd.argument())) {
                    deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(),
                            "请在 /ppt 后附上演示主题，例如：/ppt 2026 年度工作总结");
                    return;
                }
                if (checkGroupLimitForMode(ctx, AgentModeEnum.PPT)) {
                    executeNewBranchTask(ctx, trunkState, AgentModeEnum.PPT, cmd.argument());
                }
                return;
            }
            case START_WEB_APP -> {
                if (!StringUtils.hasText(cmd.argument())) {
                    deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(),
                            "请在 /web 后附上网页需求，例如：/web 做一个极简咖啡店官网（构建完成后可回复 /web publish 发布）");
                    return;
                }
                if (checkGroupLimitForMode(ctx, AgentModeEnum.WEB_APP)) {
                    executeNewBranchTask(ctx, trunkState, AgentModeEnum.WEB_APP, cmd.argument());
                }
                return;
            }
            case PUBLISH_WEB_APP -> {
                deliveryHelper.handlePublishWebAppCommand(
                        ctx.adapter(), ctx.inbound(), ctx.window(), ctx.isGroup(),
                        ctx.ownerUserId(), recentTasks, cmd.argument());
                return;
            }
            case CONTINUE_PPT_OUTLINE -> {
                if (!checkGroupLimitForMode(ctx, AgentModeEnum.PPT)) {
                    return;
                }
                if (uniqueOutlineTask != null) {
                    executeContinueBranchTask(ctx, trunkState, uniqueOutlineTask, cmd.rawText());
                } else {
                    executeTrunkChat(ctx, trunkState, recentTasks, cmd.rawText());
                }
                return;
            }
            default -> {
                // CONTINUE_CURRENT: 先检查前缀显式 #seq，再走 Slow Path 轻量 Router
            }
        }

        Integer leadingSeq = ChannelCommandRouter.parseLeadingExplicitTaskSeq(cmd.rawText());
        if (leadingSeq != null && !ChannelCommandRouter.looksLikePublishRequest(cmd.rawText())) {
            ChannelTaskPO explicitTask = deliveryHelper.findTaskBySeq(ctx.window(), recentTasks, leadingSeq);
            if (explicitTask != null) {
                String effectivePrompt = ChannelCommandRouter.stripLeadingTaskSeq(cmd.rawText());
                if (!StringUtils.hasText(effectivePrompt)) {
                    deliveryHelper.replyBareTaskSeqUsageHint(ctx.adapter(), ctx.inbound(), explicitTask);
                    return;
                }
                AgentModeEnum taskMode = AgentModeEnum.fromCode(explicitTask.getMode()).orElse(AgentModeEnum.PPT);
                if (checkGroupLimitForMode(ctx, taskMode)) {
                    executeContinueBranchTask(ctx, trunkState, explicitTask, effectivePrompt);
                }
                return;
            }
        }

        if (properties.getChannel().getRouter().isEnabled()) {
            List<ChatMessagePO> recentTrunkMsgs = loadRecentTrunkMessagesForRouter(trunkState.trunkConv());
            ChannelIntentDecision intent = channelIntentRouter.route(ChannelIntentRouteParam.builder()
                    .userText(cmd.rawText())
                    .recentTrunkMessages(recentTrunkMsgs)
                    .recentTasks(recentTasks)
                    .chatScope(ctx.scope())
                    .build());
            dispatchRouterIntent(ctx, trunkState, recentTasks, cmd.rawText(), intent);
            return;
        }

        if (checkGroupLimit(ctx, GroupLimitKind.CHAT)) {
            executeTrunkChat(ctx, trunkState, recentTasks, cmd.rawText());
        }
    }

    private void dispatchRouterIntent(
            WindowContext ctx,
            TrunkState trunkState,
            List<ChannelTaskPO> recentTasks,
            String rawText,
            ChannelIntentDecision intent) {

        ChannelIntentActionEnum action = intent != null ? intent.action() : ChannelIntentActionEnum.DIRECT_CHAT;
        switch (action) {
            case START_PPT -> {
                if (checkGroupLimitForMode(ctx, AgentModeEnum.PPT)) {
                    executeNewBranchTask(ctx, trunkState, AgentModeEnum.PPT, rawText);
                }
            }
            case START_WEB_APP -> {
                if (checkGroupLimitForMode(ctx, AgentModeEnum.WEB_APP)) {
                    executeNewBranchTask(ctx, trunkState, AgentModeEnum.WEB_APP, rawText);
                }
            }
            case CONTINUE_TASK -> {
                ChannelTaskPO targetTask = deliveryHelper.findTaskBySeq(ctx.window(), recentTasks, intent.targetTaskSeq());
                if (targetTask == null) {
                    if (checkGroupLimit(ctx, GroupLimitKind.CHAT)) {
                        executeTrunkChat(ctx, trunkState, recentTasks, rawText);
                    }
                    return;
                }
                AgentModeEnum taskMode = AgentModeEnum.fromCode(targetTask.getMode()).orElse(AgentModeEnum.PPT);
                if (checkGroupLimitForMode(ctx, taskMode)) {
                    executeContinueBranchTask(ctx, trunkState, targetTask, rawText);
                }
            }
            case PUBLISH_WEB_APP -> {
                ChannelTaskPO targetTask = deliveryHelper.findTaskBySeq(ctx.window(), recentTasks, intent.targetTaskSeq());
                if (targetTask == null || !AgentModeEnum.WEB_APP.matches(targetTask.getMode())) {
                    deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(),
                            "未找到对应的网页应用任务，请发送 /tasks 查看任务编号后再试。");
                    return;
                }
                deliveryHelper.publishWebAppTask(
                        ctx.adapter(), ctx.inbound(), ctx.isGroup(), ctx.ownerUserId(), targetTask, null);
            }
            case CLARIFY -> handleClarifyDecision(ctx, recentTasks, rawText, intent);

            default -> {
                if (checkGroupLimit(ctx, GroupLimitKind.CHAT)) {
                    executeTrunkChat(ctx, trunkState, recentTasks, rawText);
                }
            }
        }
    }

    private void executeTrunkChat(
            WindowContext ctx,
            TrunkState trunkState,
            List<ChannelTaskPO> recentTasks,
            String userText) {
        ConversationDTO trunkConv = ensureTrunkConversation(ctx, trunkState, userText);
        if (trunkConv == null || trunkConv.getId() == null) {
            deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(), "创建对话会话失败，请稍后重试。");
            return;
        }
        String tasksPrefix = ChannelContextFormatter.formatRecentTasksForTrunk(recentTasks);
        String promptPrefix = combinePromptPrefix(tasksPrefix, ctx.speakerPromptPrefix());
        submitAndAck(ctx, null, trunkConv, userText, promptPrefix, false, false);
    }

    private void executeNewBranchTask(
            WindowContext ctx,
            TrunkState trunkState,
            AgentModeEnum mode,
            String userPrompt) {
        String trunkContextPrefix = "";
        Long lastTrunkMsgId = 0L;
        if (trunkState.trunkConv() != null && trunkState.trunkConv().getId() != null) {
            Long trunkConvId = trunkState.trunkConv().getId();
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
                .lastTrunkMsgId(lastTrunkMsgId)
                .build());

        String combinedPrefix = combinePromptPrefix(trunkContextPrefix, ctx.speakerPromptPrefix());
        submitAndAck(ctx, task, branchConv, userPrompt, combinedPrefix, true, false);
    }

    private void executeContinueBranchTask(
            WindowContext ctx,
            TrunkState trunkState,
            ChannelTaskPO task,
            String userPrompt) {
        ConversationDTO branchConv = deliveryHelper.findActiveBranchConversationOrArchive(
                ctx.adapter(), ctx.inbound(), ctx.ownerUserId(), task,
                "任务 #" + task.getTaskSeq() + " 关联的会话已在 Web 工作台被删除，已自动归档该任务卡。请发送 /ppt 或 /web 重新创建。");
        if (branchConv == null) {
            return;
        }

        String deltaPrefix = "";
        Long latestTrunkMsgId = null;
        if (trunkState.trunkConv() != null && trunkState.trunkConv().getId() != null) {
            Long trunkConvId = trunkState.trunkConv().getId();
            Long afterMsgId = task.getLastTrunkMsgId() != null ? task.getLastTrunkMsgId() : 0L;
            List<ChatMessagePO> deltaMsgs = turnPersistenceManager.listMessagesAfterId(
                    MessageDeltaQueryParam.of(trunkConvId, afterMsgId, DELTA_MAX_MESSAGES));
            deltaPrefix = ChannelContextFormatter.formatRecentTrunkDelta(deltaMsgs, DELTA_MAX_CHARS);
            latestTrunkMsgId = turnPersistenceManager.findLatestMessageId(trunkConvId);
        }

        channelTaskManager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                .taskId(task.getId())
                .status(ChannelTaskStatusEnum.RUNNING.getCode())
                .lastTrunkMsgId(latestTrunkMsgId)
                .build());

        String combinedPrefix = combinePromptPrefix(deltaPrefix, ctx.speakerPromptPrefix());
        submitAndAck(ctx, task, branchConv, userPrompt, combinedPrefix, true, true);
    }

    private void submitAndAck(
            WindowContext ctx,
            ChannelTaskPO task,
            ConversationDTO targetConv,
            String userPrompt,
            String promptPrefix,
            boolean heavyTask,
            boolean continuingTask) {

        InternalSubmitTurnParam turnParam = InternalSubmitTurnParam.builder()
                .userId(ctx.ownerUserId())
                .conversationId(targetConv.getId())
                .content(userPrompt)
                .promptPrefix(StringUtils.hasText(promptPrefix) ? promptPrefix : null)
                .senderLabel(ctx.senderLabelForTurn())
                .senderChannel(ctx.inbound().getChannelType().getCode())
                .enableThinking(Boolean.TRUE)
                .enableWebSearch(Boolean.FALSE)
                .completionCallback(result -> deliveryHelper.deliverTurnCompletion(
                        ctx.adapter(), ctx.inbound(), ctx.isGroup(), task, result))
                .build();

        try {
            turnService.submitInternalTurn(turnParam);
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.TURN_ACTIVE_CONFLICT) {
                String busyMsg = (task != null && task.getTaskSeq() != null)
                        ? ("任务 #" + task.getTaskSeq() + " 仍在处理中，期间你仍可正常与我对话。")
                        : "当前任务仍在处理中，请稍候片刻。";
                deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(), busyMsg);
                return;
            }
            logger.warn("提交内部 IM 轮次失败：convId={}, code={}, msg={}",
                    targetConv.getId(), be.getErrorCode(), be.getMessage());
            deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(),
                    be.getMessage() != null ? be.getMessage() : "提交任务失败，请稍后重试。");
            return;
        }

        if (heavyTask) {
            deliveryHelper.replyHeavyTaskAck(ctx.adapter(), ctx.inbound(), task, targetConv.getMode(), continuingTask);
        }
    }

    private boolean resolveClarifyReplyIfPending(
            WindowContext ctx,
            TrunkState trunkState,
            List<ChannelTaskPO> recentTasks) {
        PendingClarifyState state = ingressGuard.consumeClarifyState(buildClarifyKey(ctx));
        if (state == null || state.candidateSeqs().isEmpty()) {
            return false;
        }

        String replyText = ctx.inbound().getTextContent() != null ? ctx.inbound().getTextContent().trim() : "";
        if (replyText.startsWith("/")) {
            return false;
        }

        Integer selectedSeq = ChannelIngressGuard.matchClarifyCandidate(replyText, state.candidateSeqs(), recentTasks);
        if (selectedSeq == null) {
            return false;
        }

        ChannelTaskPO targetTask = deliveryHelper.findTaskBySeq(ctx.window(), recentTasks, selectedSeq);
        if (targetTask == null) {
            deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(),
                    "未找到任务 #" + selectedSeq + "，请发送 /tasks 查看最新任务列表。");
            return true;
        }

        if (ChannelIntentActionEnum.PUBLISH_WEB_APP.matches(state.originalAction())
                && AgentModeEnum.WEB_APP.matches(targetTask.getMode())) {
            deliveryHelper.publishWebAppTask(
                    ctx.adapter(), ctx.inbound(), ctx.isGroup(), ctx.ownerUserId(), targetTask, null);
            return true;
        }

        AgentModeEnum taskMode = AgentModeEnum.fromCode(targetTask.getMode()).orElse(AgentModeEnum.PPT);
        if (!checkGroupLimitForMode(ctx, taskMode)) {
            return true;
        }
        String originalPrompt = StringUtils.hasText(state.originalText()) ? state.originalText() : replyText;
        executeContinueBranchTask(ctx, trunkState, targetTask, originalPrompt);
        return true;
    }

    private void handleClarifyDecision(
            WindowContext ctx,
            List<ChannelTaskPO> recentTasks,
            String originalText,
            ChannelIntentDecision decision) {
        List<Integer> candidates = decision.clarifyCandidateSeqs();
        if (candidates == null || candidates.size() < 2) {
            deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(),
                    "请发送 /tasks 查看当前任务列表，并用 #编号 指明你要操作的任务。");
            return;
        }

        List<ChannelTaskPO> candidateTasks = new ArrayList<>();
        boolean allWebApp = true;
        for (Integer seq : candidates) {
            ChannelTaskPO t = deliveryHelper.findTaskBySeq(ctx.window(), recentTasks, seq);
            if (t != null) {
                candidateTasks.add(t);
                if (!AgentModeEnum.WEB_APP.matches(t.getMode())) {
                    allWebApp = false;
                }
            }
        }
        if (candidateTasks.size() < 2) {
            deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(),
                    "请发送 /tasks 查看当前任务列表，并用 #编号 指明你要操作的任务。");
            return;
        }

        String originalAction = (allWebApp && ChannelCommandRouter.looksLikePublishRequest(originalText))
                ? ChannelIntentActionEnum.PUBLISH_WEB_APP.getCode()
                : ChannelIntentActionEnum.CONTINUE_TASK.getCode();
        ingressGuard.saveClarifyState(
                buildClarifyKey(ctx), new PendingClarifyState(originalText, originalAction, candidates));
        deliveryHelper.replyClarifyOptions(ctx.adapter(), ctx.inbound(), decision.clarifyQuestion(), candidateTasks);
    }

    private TrunkState loadOrHealTrunkState(WindowContext ctx) {
        ChannelConversationBindingPO binding = channelBindingManager.findChatBinding(ChannelChatBindingParam.builder()
                .channelType(ctx.window().getChannelType())
                .appId(ctx.window().getAppId())
                .chatScope(ctx.window().getChatScope())
                .externalChatId(ctx.window().getExternalChatId())
                .build());
        if (binding == null || binding.getTrunkConversationId() == null) {
            return new TrunkState(binding, null);
        }

        try {
            ConversationDTO trunk = conversationService.findOwnedConversation(
                    ctx.ownerUserId(), binding.getTrunkConversationId());
            return new TrunkState(binding, trunk);
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.NOT_FOUND || be.getErrorCode() == ErrorCodeEnum.FORBIDDEN) {
                logger.info("检测到 IM 常驻主干会话悬挂指针（已在 Web 端删除或换主），自动清理自愈：bindingId={}, convId={}",
                        binding.getId(), binding.getTrunkConversationId());
                channelBindingManager.clearTrunkConversation(binding.getId());
                return new TrunkState(binding, null);
            }
            throw be;
        }
    }

    private ConversationDTO ensureTrunkConversation(WindowContext ctx, TrunkState trunkState, String initialTopic) {
        if (trunkState != null && trunkState.trunkConv() != null) {
            return trunkState.trunkConv();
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
        return created;
    }

    private void resetWindowTrunkAndTasks(WindowContext ctx, TrunkState trunkState) {
        if (trunkState != null && trunkState.binding() != null && trunkState.binding().getId() != null) {
            channelBindingManager.clearTrunkConversation(trunkState.binding().getId());
        }
        channelTaskManager.archiveWindowTasks(ctx.window());
        deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(),
                "已开启新对话，请直接发送你的问题，或发送 /ppt <主题>、/web <需求>。");
    }

    private void handleBindCommand(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            ChannelChatScopeEnum scope,
            String codeArg) {
        if (!StringUtils.hasText(codeArg)) {
            deliveryHelper.safeReplyText(adapter, inbound,
                    "请在 /bind 后附上 8 位绑定码，例如：/bind A7K9P2M4\n"
                            + "获取方式：登录 " + deliveryHelper.resolvePublicBaseUrl() + " → 个人中心 → 账号安全 → 生成绑定码。");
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
            deliveryHelper.replyBindSuccess(adapter, inbound, scope, res);
        } catch (BusinessException be) {
            deliveryHelper.safeReplyText(adapter, inbound,
                    be.getMessage() != null ? be.getMessage() : "绑定码无效或已过期，请重新获取。");
        }
    }

    private boolean checkGroupLimitForMode(WindowContext ctx, AgentModeEnum mode) {
        if (mode == AgentModeEnum.PPT) {
            return checkGroupLimit(ctx, GroupLimitKind.PPT);
        }
        if (mode == AgentModeEnum.WEB_APP) {
            return checkGroupLimit(ctx, GroupLimitKind.WEB);
        }
        return true;
    }

    private boolean checkGroupLimit(WindowContext ctx, GroupLimitKind kind) {
        if (!ctx.isGroup()) {
            return true;
        }
        if (ingressGuard.checkAndIncrementGroupLimit(
                kind, ctx.inbound().getChannelType().getCode(), ctx.bindingChatId())) {
            return true;
        }
        String msg = switch (kind) {
            case PPT -> "本群本小时 PPT 生成次数已达上限，请稍后再试。";
            case WEB -> "本群本小时网页应用构建次数已达上限，请稍后再试。";
            case CHAT -> "本群本小时对话次数已达上限，请稍后再试。";
        };
        deliveryHelper.safeReplyText(ctx.adapter(), ctx.inbound(), msg);
        return false;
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
        return ChannelIngressGuard.buildClarifyKey(
                ctx.window().getChannelType(),
                ctx.window().getAppId(),
                ctx.window().getChatScope(),
                ctx.window().getExternalChatId(),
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

    private static String resolveEffectiveAppId(ChannelInboundMessageDTO inbound, ChannelAdapterStrategy adapter) {
        if (StringUtils.hasText(inbound.getAppId())) {
            return inbound.getAppId().trim();
        }
        return adapter.appId() != null ? adapter.appId().trim() : "";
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

    private static String safePart(String raw) {
        return raw != null ? raw.trim() : "";
    }
}
