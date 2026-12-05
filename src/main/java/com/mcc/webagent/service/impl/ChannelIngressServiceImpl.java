package com.mcc.webagent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.agent.mode.HarnessAgentExecutor;
import com.mcc.webagent.channel.router.ChannelCommandDecision;
import com.mcc.webagent.channel.router.ChannelCommandRouter;
import com.mcc.webagent.channel.router.ChannelIntentDecision;
import com.mcc.webagent.channel.router.ChannelIntentRouter;
import com.mcc.webagent.channel.util.ChannelContextFormatter;
import com.mcc.webagent.channel.util.GroupSpeakerLabelUtils;
import com.mcc.webagent.channel.util.PptOutlineFormatter;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelCommandActionEnum;
import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelIntentActionEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArtifactDownloadSignUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.ChannelBindingManager;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.ChannelBindByCodeParam;
import com.mcc.webagent.model.param.ChannelChatBindingParam;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.ChannelIdentityQueryParam;
import com.mcc.webagent.model.param.ChannelIntentRouteParam;
import com.mcc.webagent.model.param.ChannelTaskCreateParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.param.CreateChannelConversationParam;
import com.mcc.webagent.model.param.InternalSubmitTurnParam;
import com.mcc.webagent.model.param.MessageDeltaQueryParam;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.po.ChannelConversationBindingPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.vo.PublishResultVO;
import com.mcc.webagent.service.ArtifactService;
import com.mcc.webagent.service.ChannelBindService;
import com.mcc.webagent.service.ChannelIngressService;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.service.TurnService;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * IM 多渠道 SuperAgent 主干-分支双轨入站编排总控服务（飞书 / QQ 机器人共用）：
 * <ol>
 *   <li>Step A–C：Redis {@code SETNX} 事件去重、非文本消息友好降级、窗口短粒度串行锁（Lua 原子释放）；</li>
 *   <li>Step D–E：优先处理 {@code /bind} / {@code /help}，私聊强制绑定 / 群聊系统服务号与停用态校验；</li>
 *   <li>Fast / Slow 双层路由：
 *     <ul>
 *       <li>未绑定群友或停用账号 0ms 硬拦截直通常驻 {@code trunk_conversation_id}（不调 Slow Router、不冲掉主干、不穿透分支）；</li>
 *       <li>已绑定用户先匹配 120s 待确认 {@code CLARIFY} 续接，再走 0ms Fast Path（{@code /new}、{@code /tasks}、{@code /ppt}、{@code /web}、{@code /web publish [#seq]}、唯一近期 {@code OUTLINE_DRAFT} 粘性确认），最后走轻量非思考 {@code ChannelIntentRouter} 并由代码确定性裁决；</li>
 *     </ul>
 *   </li>
 *   <li>主干-分支双轨执行：新建分支 Inline 注入主干近期原文，续接分支仅附带 {@code <recent_trunk_delta>}，后台运行期间主干仍可并发闲聊；</li>
 *   <li>Milestone 双向回流：大纲、PPT 导出、Web 预览与发布里程碑自动更新 {@code channel_task}、写入主干消息流与 {@code AgentState} 并驱逐 JVM 缓存（主干忙碌时入 Redis 待排空队列）。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Service
@RequiredArgsConstructor
public class ChannelIngressServiceImpl implements ChannelIngressService {

    private static final Logger logger = LoggerFactory.getLogger(ChannelIngressServiceImpl.class);

    private static final DateTimeFormatter HOUR_BUCKET_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHH");
    private static final int MIN_DEDUP_TTL_SECONDS = 60;
    private static final int MIN_CHAT_LOCK_TTL_SECONDS = 5;
    private static final int MIN_CLARIFY_TTL_SECONDS = 10;
    private static final long GROUP_RATE_LIMIT_TTL_HOURS = 2L;
    private static final long TRUNK_PENDING_NOTES_TTL_HOURS = 1L;
    private static final int MAX_PENDING_NOTES_DRAIN = 20;
    private static final int ROUTER_TRUNK_CONTEXT_CAP = 8;
    private static final int LOCK_MAX_ATTEMPTS = 3;
    private static final long LOCK_RETRY_SLEEP_MS = 50L;

    private static final Pattern LEADING_TASK_SEQ_PATTERN =
            Pattern.compile("^\\s*[#＃]([1-9]\\d{0,4})(?![0-9a-fA-F])(?:\\s+|$)");
    private static final Pattern INLINE_TASK_SEQ_TOKEN_PATTERN =
            Pattern.compile("(?<![a-zA-Z0-9_/])[#＃][1-9]\\d{0,4}(?![0-9a-fA-F])");
    private static final Pattern CLARIFY_BARE_SEQ_PATTERN =
            Pattern.compile("^(?:第|选|选择|任务)?\\s*([1-9]\\d{0,4})\\s*(?:个|号)?$");

    static final DefaultRedisScript<Long> RELEASE_CHAT_LOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then "
                    + "return redis.call('DEL', KEYS[1]) "
                    + "else return 0 end",
            Long.class);

    private final WebAgentProperties properties;
    private final JwtUtils jwtUtils;
    private final ChannelAdapterExecutor adapterExecutor;
    private final ChannelCommandRouter commandRouter;
    private final ChannelIntentRouter channelIntentRouter;
    private final ChannelBindService channelBindService;
    private final ChannelBindingManager channelBindingManager;
    private final ChannelTaskManager channelTaskManager;
    private final UserAccountManager userAccountManager;
    private final ConversationService conversationService;
    private final TurnService turnService;
    private final TurnPersistenceManager turnPersistenceManager;
    private final AgentStateManager agentStateManager;
    private final HarnessAgentExecutor harnessAgentExecutor;
    private final PptDeckManager pptDeckManager;
    private final ArtifactService artifactService;
    private final SiteService siteService;
    private final PublishService publishService;
    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper jackson2;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    private enum GroupLimitKind {
        CHAT,
        PPT,
        WEB
    }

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

    private record TrunkState(
            ChannelConversationBindingPO binding,
            ConversationDTO trunkConv,
            ConversationDTO legacyBranchConv) {
    }

    private record PendingClarifyState(
            String originalText,
            String originalAction,
            List<Integer> candidateSeqs) {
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

        // Step A: Redis SETNX 幂等去重
        if (!acquireEventDedup(inbound)) {
            logger.debug("忽略重复 IM 入站事件：channel={}, eventId={}",
                    inbound.getChannelType().getCode(), inbound.getEventId());
            return;
        }

        // Step B: 非文本消息降级
        if (inbound.isUnsupportedMessageType()) {
            safeReplyText(adapter, inbound, "当前暂仅支持文字消息，请直接发送文字或指令（回复 /help 查看帮助）。");
            return;
        }

        String appId = resolveEffectiveAppId(inbound, adapter);
        String bindingChatId = inbound.resolveBindingChatId();
        ChannelChatScopeEnum scope = inbound.getChatScope() != null ? inbound.getChatScope() : ChannelChatScopeEnum.DM;
        String lockKey = RedisKeyConstant.buildChannelChatLockKey(
                inbound.getChannelType().getCode(), appId, scope.getCode(), bindingChatId);
        String lockToken = UUID.randomUUID().toString();

        // Step C: 按聊天窗口短粒度 Redis 串行锁
        if (!acquireChatLock(lockKey, lockToken)) {
            safeReplyText(adapter, inbound, "当前对话正在处理上一条消息，请稍候片刻再试。");
            return;
        }

        try {
            processWithinChatLock(adapter, inbound, appId, bindingChatId, scope);
        } catch (Exception e) {
            logger.error("处理 IM 入站消息未捕获异常：channel={}, scope={}, eventId={}, error={}",
                    inbound.getChannelType().getCode(), scope.getCode(), inbound.getEventId(), e.getMessage(), e);
            safeReplyText(adapter, inbound, "服务暂时开小差了，请稍后重试。");
        } finally {
            releaseChatLock(lockKey, lockToken);
        }
    }

    private void processWithinChatLock(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            String bindingChatId,
            ChannelChatScopeEnum scope) {

        // Step D: 优先处理 /bind 与 /help（无需依赖历史会话或身份）
        ChannelCommandDecision quickDecision = commandRouter.route(inbound.getTextContent(), null, null, null);
        if (quickDecision.action() == ChannelCommandActionEnum.BIND) {
            handleBindCommand(adapter, inbound, appId, scope, quickDecision.argument());
            return;
        }
        if (quickDecision.action() == ChannelCommandActionEnum.HELP) {
            safeReplyText(adapter, inbound, buildHelpText(scope));
            return;
        }

        // Step E: 解析发送者身份与窗口归属
        WindowContext ctx = scope == ChannelChatScopeEnum.GROUP
                ? resolveGroupContext(adapter, inbound, appId, bindingChatId)
                : resolveDmContext(adapter, inbound, appId, bindingChatId);
        if (ctx == null) {
            return;
        }

        // Step F: 主干-分支双轨 + Fast/Slow 路由编排
        orchestrateWindowMessage(ctx);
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
            safeReplyText(adapter, inbound,
                    "请先绑定你的 Epsilon 账号后使用：\n"
                            + "1. 登录 " + resolvePublicBaseUrl() + " → 个人中心 → 账号安全\n"
                            + "2. 点击生成 8 位绑定码\n"
                            + "3. 在此回复：/bind <8位绑定码>");
            return null;
        }

        Long ownerUserId = identity.getUserId();
        UserPO activeOwner = resolveActiveUserOrNull(ownerUserId);
        if (activeOwner == null) {
            logger.warn("拦截已停用或失效用户的 IM 私聊请求：channel={}, userId={}, extUserId={}",
                    inbound.getChannelType().getCode(), ownerUserId, inbound.getExternalUserId());
            safeReplyText(adapter, inbound, "你的 Epsilon 账号当前已停用或不可用，请联系管理员处理。");
            return null;
        }

        ChannelTaskWindowParam window = ChannelTaskWindowParam.of(
                inbound.getChannelType().getCode(), appId, ChannelChatScopeEnum.DM.getCode(), bindingChatId);
        String creatorLabel = StringUtils.hasText(activeOwner.getNickname())
                ? activeOwner.getNickname().trim()
                : safePart(inbound.getExternalNickname());
        return new WindowContext(
                adapter,
                inbound,
                appId,
                bindingChatId,
                ChannelChatScopeEnum.DM,
                window,
                ownerUserId,
                String.valueOf(ownerUserId),
                true,
                false,
                creatorLabel);
    }

    private WindowContext resolveGroupContext(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            String bindingChatId) {
        Long groupBotUserId = properties.getChannel().getGroupBotUserId();
        if (groupBotUserId == null || groupBotUserId <= 0L) {
            logger.error("IM 群聊未配置系统群服务账号 webagent.channel.group-bot-user-id");
            safeReplyText(adapter, inbound, "群聊助手尚未完成服务账号配置，请联系管理员设置系统群服务账号。");
            return null;
        }
        try {
            userAccountManager.findActiveUserById(groupBotUserId);
        } catch (BusinessException be) {
            logger.error("IM 群聊系统服务账号无效或已被禁用：groupBotUserId={}, error={}",
                    groupBotUserId, be.getMessage());
            safeReplyText(adapter, inbound, "群聊助手服务账号暂不可用，请联系管理员检查配置。");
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

        String boundNickname = activeBoundUser != null ? activeBoundUser.getNickname() : null;
        String speakerLabel = GroupSpeakerLabelUtils.resolve(
                boundNickname,
                inbound.getExternalNickname(),
                inbound.getChannelType().getCode(),
                inbound.getExternalGroupId(),
                inbound.getExternalUserId());

        ChannelTaskWindowParam window = ChannelTaskWindowParam.of(
                inbound.getChannelType().getCode(), appId, ChannelChatScopeEnum.GROUP.getCode(), bindingChatId);
        String agentUserKey = "group:" + inbound.getChannelType().getCode() + ":" + bindingChatId;
        return new WindowContext(
                adapter,
                inbound,
                appId,
                bindingChatId,
                ChannelChatScopeEnum.GROUP,
                window,
                groupBotUserId,
                agentUserKey,
                boundIdentity != null,
                boundAccountDisabled,
                speakerLabel);
    }

    private void orchestrateWindowMessage(WindowContext ctx) {
        TrunkState trunkState = loadOrHealTrunkState(ctx);
        int maxRecentTasks = Math.max(1, properties.getChannel().getRouter().getMaxRecentTasks());
        List<ChannelTaskPO> recentTasks = channelTaskManager.listRecentActiveTasks(ctx.window(), maxRecentTasks);

        // 1. 未绑定/停用群友硬门禁：0ms、0 Token、绝不触发 Slow Path Router、直通主干 CHAT
        if (ctx.isGroup() && !ctx.boundUser()) {
            handleUnboundGroupMessage(ctx, trunkState, recentTasks);
            return;
        }

        // 2. 已绑定用户优先检查 120s 待确认 CLARIFY 续接
        if (resolveClarifyReplyIfPending(ctx, trunkState, recentTasks)) {
            return;
        }

        // 3. Fast Path + Slow Path 双层路由
        routeBoundMessageWithFastAndSlowPath(ctx, trunkState, recentTasks);
    }

    private void handleUnboundGroupMessage(
            WindowContext ctx,
            TrunkState trunkState,
            List<ChannelTaskPO> recentTasks) {
        ChannelTaskPO uniqueOutlineTask = findUniqueRecentOutlineDraftTask(recentTasks);
        ChannelCommandDecision cmd = routeFastPathWithOutlineHint(
                ctx.inbound().getTextContent(), uniqueOutlineTask, trunkState.legacyBranchConv());

        switch (cmd.action()) {
            case LIST_TASKS -> safeReplyText(
                    ctx.adapter(), ctx.inbound(), ChannelContextFormatter.formatTaskListForUser(recentTasks));

            case START_PPT -> replyGroupUnboundPermissionDenied(ctx, "群聊 /ppt 功能", "生成演示文稿");

            case START_WEB_APP -> replyGroupUnboundPermissionDenied(ctx, "群聊 /web 功能", "构建网页应用");

            case PUBLISH_WEB_APP -> replyGroupUnboundPermissionDenied(ctx, "群聊网页应用发布", "发布网页应用");

            case NEW_CHAT -> {
                if (hasAnyOutlineDraft(recentTasks, trunkState.legacyBranchConv())) {
                    replyOutlineProtectionForUnbound(ctx);
                    return;
                }
                resetWindowTrunkAndTasks(ctx, trunkState);
            }

            case CONTINUE_PPT_OUTLINE -> replyOutlineProtectionForUnbound(ctx);

            default -> {
                if (!properties.getChannel().isAllowUnboundGroupChat()) {
                    safeReplyText(ctx.adapter(), ctx.inbound(),
                            "当前群聊需先绑定 Epsilon 账号才可对话，请登录 " + resolvePublicBaseUrl()
                                    + " 获取绑定码后回复 /bind <绑定码>。");
                    return;
                }
                if (!checkAndIncrementGroupLimit(
                        GroupLimitKind.CHAT, ctx.inbound().getChannelType().getCode(), ctx.bindingChatId())) {
                    safeReplyText(ctx.adapter(), ctx.inbound(), "本群本小时对话次数已达上限，请稍后再试。");
                    return;
                }
                executeTrunkChat(ctx, trunkState, cmd.rawText());
            }
        }
    }

    private void routeBoundMessageWithFastAndSlowPath(
            WindowContext ctx,
            TrunkState trunkState,
            List<ChannelTaskPO> recentTasks) {

        ChannelTaskPO uniqueOutlineTask = findUniqueRecentOutlineDraftTask(recentTasks);
        ChannelCommandDecision cmd = routeFastPathWithOutlineHint(
                ctx.inbound().getTextContent(), uniqueOutlineTask, trunkState.legacyBranchConv());

        switch (cmd.action()) {
            case NEW_CHAT -> {
                clearClarifyState(ctx);
                resetWindowTrunkAndTasks(ctx, trunkState);
                return;
            }
            case LIST_TASKS -> {
                safeReplyText(ctx.adapter(), ctx.inbound(), ChannelContextFormatter.formatTaskListForUser(recentTasks));
                return;
            }
            case START_PPT -> {
                if (!StringUtils.hasText(cmd.argument())) {
                    safeReplyText(ctx.adapter(), ctx.inbound(), "请在 /ppt 后附上演示主题，例如：/ppt 2026 年度工作总结");
                    return;
                }
                if (!checkGroupBranchLimit(ctx, AgentModeEnum.PPT)) {
                    return;
                }
                executeNewBranchTask(ctx, trunkState, AgentModeEnum.PPT, cmd.argument());
                return;
            }
            case START_WEB_APP -> {
                if (!StringUtils.hasText(cmd.argument())) {
                    safeReplyText(ctx.adapter(), ctx.inbound(),
                            "请在 /web 后附上网页需求，例如：/web 做一个极简咖啡店官网（构建完成后可回复 /web publish 发布）");
                    return;
                }
                if (!checkGroupBranchLimit(ctx, AgentModeEnum.WEB_APP)) {
                    return;
                }
                executeNewBranchTask(ctx, trunkState, AgentModeEnum.WEB_APP, cmd.argument());
                return;
            }
            case PUBLISH_WEB_APP -> {
                handlePublishWebAppCommand(ctx, trunkState, recentTasks, cmd.argument());
                return;
            }
            case CONTINUE_PPT_OUTLINE -> {
                if (!checkGroupBranchLimit(ctx, AgentModeEnum.PPT)) {
                    return;
                }
                if (uniqueOutlineTask != null) {
                    executeContinueBranchTask(ctx, trunkState, uniqueOutlineTask, cmd.rawText());
                } else if (trunkState.legacyBranchConv() != null) {
                    submitAndAck(ctx, trunkState, null, trunkState.legacyBranchConv(),
                            cmd.rawText(), ctx.speakerPromptPrefix(), true, false);
                } else {
                    executeTrunkChat(ctx, trunkState, cmd.rawText());
                }
                return;
            }
            default -> {
                // CONTINUE_CURRENT: 先检查前缀显式 #seq，再走 Slow Path 轻量 Router
            }
        }

        // Fast Path 前缀显式 #seq 续改（例如 "#2 换成深蓝科技"），避开显式发布语义交给 Slow Path
        Integer leadingSeq = parseLeadingExplicitTaskSeq(cmd.rawText());
        if (leadingSeq != null && !looksLikePublishRequest(cmd.rawText())) {
            ChannelTaskPO explicitTask = findTaskBySeq(ctx.window(), recentTasks, leadingSeq);
            if (explicitTask != null) {
                String effectivePrompt = stripLeadingTaskSeq(cmd.rawText());
                if (!StringUtils.hasText(effectivePrompt)) {
                    replyBareTaskSeqUsageHint(ctx, explicitTask);
                    return;
                }
                AgentModeEnum taskMode = AgentModeEnum.fromCode(explicitTask.getMode()).orElse(AgentModeEnum.PPT);
                if (!checkGroupBranchLimit(ctx, taskMode)) {
                    return;
                }
                executeContinueBranchTask(ctx, trunkState, explicitTask, effectivePrompt);
                return;
            }
        }

        // Slow Path 轻量 SuperAgent Router（仅已绑定用户的自然语言触发）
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

        // Router 关闭时回落常驻主干 CHAT
        if (ctx.isGroup() && !checkAndIncrementGroupLimit(
                GroupLimitKind.CHAT, ctx.inbound().getChannelType().getCode(), ctx.bindingChatId())) {
            safeReplyText(ctx.adapter(), ctx.inbound(), "本群本小时对话次数已达上限，请稍后再试。");
            return;
        }
        executeTrunkChat(ctx, trunkState, cmd.rawText());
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
                if (!checkGroupBranchLimit(ctx, AgentModeEnum.PPT)) {
                    return;
                }
                executeNewBranchTask(ctx, trunkState, AgentModeEnum.PPT, rawText);
            }
            case START_WEB_APP -> {
                if (!checkGroupBranchLimit(ctx, AgentModeEnum.WEB_APP)) {
                    return;
                }
                executeNewBranchTask(ctx, trunkState, AgentModeEnum.WEB_APP, rawText);
            }
            case CONTINUE_TASK -> {
                ChannelTaskPO targetTask = findTaskBySeq(ctx.window(), recentTasks, intent.targetTaskSeq());
                if (targetTask == null) {
                    if (ctx.isGroup() && !checkAndIncrementGroupLimit(
                            GroupLimitKind.CHAT, ctx.inbound().getChannelType().getCode(), ctx.bindingChatId())) {
                        safeReplyText(ctx.adapter(), ctx.inbound(), "本群本小时对话次数已达上限，请稍后再试。");
                        return;
                    }
                    executeTrunkChat(ctx, trunkState, rawText);
                    return;
                }
                AgentModeEnum taskMode = AgentModeEnum.fromCode(targetTask.getMode()).orElse(AgentModeEnum.PPT);
                if (!checkGroupBranchLimit(ctx, taskMode)) {
                    return;
                }
                executeContinueBranchTask(ctx, trunkState, targetTask, rawText);
            }
            case PUBLISH_WEB_APP -> {
                ChannelTaskPO targetTask = findTaskBySeq(ctx.window(), recentTasks, intent.targetTaskSeq());
                if (targetTask == null || !AgentModeEnum.WEB_APP.matches(targetTask.getMode())) {
                    safeReplyText(ctx.adapter(), ctx.inbound(),
                            "未找到对应的网页应用任务，请发送 /tasks 查看任务编号后再试。");
                    return;
                }
                publishWebAppTask(ctx, trunkState, targetTask, null);
            }
            case CLARIFY -> handleClarifyDecision(ctx, recentTasks, rawText, intent);

            default -> {
                if (ctx.isGroup() && !checkAndIncrementGroupLimit(
                        GroupLimitKind.CHAT, ctx.inbound().getChannelType().getCode(), ctx.bindingChatId())) {
                    safeReplyText(ctx.adapter(), ctx.inbound(), "本群本小时对话次数已达上限，请稍后再试。");
                    return;
                }
                executeTrunkChat(ctx, trunkState, rawText);
            }
        }
    }

    private void executeTrunkChat(WindowContext ctx, TrunkState trunkState, String userText) {
        ConversationDTO trunkConv = ensureTrunkConversation(ctx, trunkState, userText);
        drainPendingTrunkNotes(trunkConv, ctx.agentUserKey());
        String promptPrefix = ctx.isGroup() ? ctx.speakerPromptPrefix() : null;
        submitAndAck(ctx, trunkState, null, trunkConv, userText, promptPrefix, false, false);
    }

    private void executeNewBranchTask(
            WindowContext ctx,
            TrunkState trunkState,
            AgentModeEnum mode,
            String userPrompt) {
        WebAgentProperties.Channel.Router routerCfg = properties.getChannel().getRouter();
        String trunkContextPrefix = "";
        Long lastTrunkMsgId = 0L;

        if (trunkState.trunkConv() != null && trunkState.trunkConv().getId() != null) {
            Long trunkConvId = trunkState.trunkConv().getId();
            List<ChatMessagePO> recentTrunkMsgs = turnPersistenceManager.listRecentMessages(
                    trunkConvId, routerCfg.getTrunkInlineMessages());
            trunkContextPrefix = ChannelContextFormatter.formatRecentTrunkContext(
                    recentTrunkMsgs, routerCfg.getTrunkInlineMaxChars());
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
        submitAndAck(ctx, trunkState, task, branchConv, userPrompt, combinedPrefix, true, false);
    }

    private void executeContinueBranchTask(
            WindowContext ctx,
            TrunkState trunkState,
            ChannelTaskPO task,
            String userPrompt) {
        ConversationDTO branchConv;
        try {
            branchConv = conversationService.findOwnedConversation(ctx.ownerUserId(), task.getConversationId());
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.NOT_FOUND || be.getErrorCode() == ErrorCodeEnum.FORBIDDEN) {
                logger.info("分支任务会话已在 Web 端被删除，自动归档任务卡：taskId={}, seq={}, convId={}",
                        task.getId(), task.getTaskSeq(), task.getConversationId());
                channelTaskManager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                        .taskId(task.getId())
                        .archived(Boolean.TRUE)
                        .build());
                safeReplyText(ctx.adapter(), ctx.inbound(),
                        "任务 #" + task.getTaskSeq() + " 关联的会话已在 Web 工作台被删除，已自动归档该任务卡。请发送 /ppt 或 /web 重新创建。");
                return;
            }
            throw be;
        }

        WebAgentProperties.Channel.Router routerCfg = properties.getChannel().getRouter();
        String deltaPrefix = "";
        Long latestTrunkMsgId = null;

        if (trunkState.trunkConv() != null && trunkState.trunkConv().getId() != null) {
            Long trunkConvId = trunkState.trunkConv().getId();
            Long afterMsgId = task.getLastTrunkMsgId() != null ? task.getLastTrunkMsgId() : 0L;
            List<ChatMessagePO> deltaMsgs = turnPersistenceManager.listMessagesAfterId(
                    MessageDeltaQueryParam.of(trunkConvId, afterMsgId, routerCfg.getDeltaMaxMessages()));
            deltaPrefix = ChannelContextFormatter.formatRecentTrunkDelta(deltaMsgs, routerCfg.getDeltaMaxChars());
            latestTrunkMsgId = turnPersistenceManager.findLatestMessageId(trunkConvId);
        }

        channelTaskManager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                .taskId(task.getId())
                .status(ChannelTaskStatusEnum.RUNNING.getCode())
                .lastTrunkMsgId(latestTrunkMsgId)
                .build());

        String combinedPrefix = combinePromptPrefix(deltaPrefix, ctx.speakerPromptPrefix());
        submitAndAck(ctx, trunkState, task, branchConv, userPrompt, combinedPrefix, true, true);
    }

    private void submitAndAck(
            WindowContext ctx,
            TrunkState trunkState,
            ChannelTaskPO task,
            ConversationDTO targetConv,
            String userPrompt,
            String promptPrefix,
            boolean heavyTask,
            boolean continuingTask) {

        ConversationDTO initialTrunkConv = trunkState != null ? trunkState.trunkConv() : null;
        InternalSubmitTurnParam turnParam = InternalSubmitTurnParam.builder()
                .userId(ctx.ownerUserId())
                .conversationId(targetConv.getId())
                .content(userPrompt)
                .promptPrefix(StringUtils.hasText(promptPrefix) ? promptPrefix : null)
                .senderLabel(ctx.senderLabelForTurn())
                .senderChannel(ctx.inbound().getChannelType().getCode())
                .enableThinking(Boolean.TRUE)
                .enableWebSearch(Boolean.FALSE)
                .completionCallback(result -> handleTurnCompletion(ctx, initialTrunkConv, task, result))
                .build();

        try {
            turnService.submitInternalTurn(turnParam);
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.TURN_ACTIVE_CONFLICT) {
                if (task != null && task.getTaskSeq() != null) {
                    safeReplyText(ctx.adapter(), ctx.inbound(),
                            "任务 #" + task.getTaskSeq() + " 仍在处理中，期间你仍可正常与我对话。");
                } else {
                    safeReplyText(ctx.adapter(), ctx.inbound(), "当前任务仍在处理中，请稍候片刻。");
                }
                return;
            }
            logger.warn("提交内部 IM 轮次失败：convId={}, code={}, msg={}",
                    targetConv.getId(), be.getErrorCode(), be.getMessage());
            safeReplyText(ctx.adapter(), ctx.inbound(),
                    be.getMessage() != null ? be.getMessage() : "提交任务失败，请稍后重试。");
            return;
        }

        // 【P2 重任务即时占位 ACK（占 QQ msg_seq=1）】
        if (heavyTask) {
            String seqTag = (task != null && task.getTaskSeq() != null) ? ("任务 #" + task.getTaskSeq()) : "";
            String ackMsg;
            if (AgentModeEnum.WEB_APP.matches(targetConv.getMode())) {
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
            safeReplyText(ctx.adapter(), ctx.inbound(), ackMsg);
        }
    }

    /**
     * Step G: 轮次终态异步交付回调（按 DM / Group 精准输出文本、权威大纲、{@code .pptx} 与链接，并回流里程碑至主干）。
     */
    void handleTurnCompletion(
            WindowContext ctx,
            ConversationDTO initialTrunkConv,
            ChannelTaskPO task,
            TurnCompletionResult result) {
        if (result == null) {
            return;
        }
        if (result.finalStatus() == TurnStatusEnum.ERROR) {
            markTaskFailedSilently(task, result.conversationId(), "任务执行异常");
            safeReplyText(ctx.adapter(), ctx.inbound(), "处理请求时出现异常，请稍后重试。");
            return;
        }
        if (result.finalStatus() == TurnStatusEnum.STOPPED) {
            markTaskFailedSilently(task, result.conversationId(), "任务已停止");
            safeReplyText(ctx.adapter(), ctx.inbound(), "当前任务已停止。");
            return;
        }

        AgentModeEnum mode = result.mode() != null ? result.mode() : AgentModeEnum.CHAT;
        if (mode == AgentModeEnum.WEB_APP) {
            deliverWebAppResult(ctx, initialTrunkConv, task, result);
        } else if (mode == AgentModeEnum.PPT) {
            deliverPptResult(ctx, initialTrunkConv, task, result);
        } else {
            String text = StringUtils.hasText(result.assistantText()) ? result.assistantText() : "处理完成。";
            safeReplyText(ctx.adapter(), ctx.inbound(), text);
        }
    }

    private void handlePublishWebAppCommand(
            WindowContext ctx,
            TrunkState trunkState,
            List<ChannelTaskPO> recentTasks,
            String rawArg) {
        Integer explicitSeq = ChannelCommandRouter.parseExplicitTaskSeq(rawArg);
        String remainingVersionArg = stripTaskSeqTokens(rawArg);

        Integer targetVersion = null;
        if (StringUtils.hasText(remainingVersionArg)) {
            targetVersion = parsePublishVersion(remainingVersionArg);
            if (targetVersion == null) {
                safeReplyText(ctx.adapter(), ctx.inbound(),
                        "版本号格式有误，请发送 /web publish（发布最新预览版）或 /web publish #编号 v1。");
                return;
            }
        }

        ChannelTaskPO targetTask;
        if (explicitSeq != null) {
            targetTask = findTaskBySeq(ctx.window(), recentTasks, explicitSeq);
            if (targetTask == null || !AgentModeEnum.WEB_APP.matches(targetTask.getMode())) {
                safeReplyText(ctx.adapter(), ctx.inbound(),
                        "未找到编号为 #" + explicitSeq + " 的网页应用任务，请发送 /tasks 查看任务列表。");
                return;
            }
            publishWebAppTask(ctx, trunkState, targetTask, targetVersion);
            return;
        }

        targetTask = findLatestTaskByMode(recentTasks, AgentModeEnum.WEB_APP);
        if (targetTask != null) {
            publishWebAppTask(ctx, trunkState, targetTask, targetVersion);
            return;
        }

        // 兼容 V1 旧窗口（尚未建 channel_task 记录但 legacyBranchConv 为 WEB_APP）
        if (trunkState.legacyBranchConv() != null && AgentModeEnum.WEB_APP.matches(trunkState.legacyBranchConv().getMode())) {
            publishWebAppConversation(ctx, trunkState.trunkConv(), null, trunkState.legacyBranchConv(), targetVersion);
            return;
        }

        safeReplyText(ctx.adapter(), ctx.inbound(),
                "当前聊天窗口暂无可发布的网页应用任务，请先发送 /web <需求> 构建应用，或发送 /tasks 查看任务列表。");
    }

    private void publishWebAppTask(
            WindowContext ctx,
            TrunkState trunkState,
            ChannelTaskPO task,
            Integer targetVersion) {
        ConversationDTO branchConv;
        try {
            branchConv = conversationService.findOwnedConversation(ctx.ownerUserId(), task.getConversationId());
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.NOT_FOUND || be.getErrorCode() == ErrorCodeEnum.FORBIDDEN) {
                channelTaskManager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                        .taskId(task.getId())
                        .archived(Boolean.TRUE)
                        .build());
                safeReplyText(ctx.adapter(), ctx.inbound(),
                        "任务 #" + task.getTaskSeq() + " 关联的网页应用会话已在工作台被删除，已自动归档。");
                return;
            }
            throw be;
        }
        publishWebAppConversation(ctx, trunkState.trunkConv(), task, branchConv, targetVersion);
    }

    private void publishWebAppConversation(
            WindowContext ctx,
            ConversationDTO initialTrunkConv,
            ChannelTaskPO task,
            ConversationDTO webConv,
            Integer targetVersion) {
        SiteDTO site = siteService.findByConversationId(webConv.getId());
        if (site == null || site.getId() == null) {
            safeReplyText(ctx.adapter(), ctx.inbound(), "未找到该任务关联的网页应用，请确认应用已完成构建。");
            return;
        }

        try {
            PublishResultVO published = publishService.publish(
                    new SiteVersionParam(ctx.ownerUserId(), site.getId(), targetVersion));
            String fullPublishUrl = toAbsolutePublicUrl(published.getPublishUrl());
            Integer liveVersion = published.getCurrentVersion();
            String seqPrefix = (task != null && task.getTaskSeq() != null)
                    ? ("【任务 #" + task.getTaskSeq() + "】")
                    : "";

            if (ctx.isGroup()) {
                safeReplyText(ctx.adapter(), ctx.inbound(),
                        seqPrefix + "网页应用 v" + liveVersion + " 已正式发布！全群可直接免登访问：\n"
                                + "公开访问链接：" + fullPublishUrl);
            } else {
                String workbenchUrl = resolvePublicBaseUrl() + "/c/" + webConv.getId();
                safeReplyText(ctx.adapter(), ctx.inbound(),
                        seqPrefix + "网页应用 v" + liveVersion + " 已正式发布！\n"
                                + "公开访问链接：" + fullPublishUrl + "\n"
                                + "工作台管理与回滚：" + workbenchUrl);
            }

            String taskTitle = resolveTaskDisplayTitle(task, webConv.getTitle(), "网页应用");
            String summary = "网页应用 v" + liveVersion + " 已正式发布";
            String milestoneNote = formatMilestonePrefix(task, "网页应用已发布")
                    + taskTitle + " v" + liveVersion + "，公开链接：" + fullPublishUrl;
            writeBackMilestoneToTrunk(
                    ctx, initialTrunkConv, task, webConv.getId(),
                    ChannelTaskStatusEnum.PUBLISHED, null, summary, fullPublishUrl, milestoneNote);
        } catch (BusinessException be) {
            safeReplyText(ctx.adapter(), ctx.inbound(),
                    be.getMessage() != null ? be.getMessage() : "发布失败，请确认应用已完成构建。");
        }
    }

    private void deliverWebAppResult(
            WindowContext ctx,
            ConversationDTO initialTrunkConv,
            ChannelTaskPO task,
            TurnCompletionResult result) {
        String baseText = StringUtils.hasText(result.assistantText())
                ? result.assistantText()
                : "网页应用预览版已构建完成。";
        if (result.builtSiteVersionInTurn() != null) {
            int ver = result.builtSiteVersionInTurn();
            String seqTag = (task != null && task.getTaskSeq() != null) ? ("【任务 #" + task.getTaskSeq() + "】") : "";
            String publishHint = (task != null && task.getTaskSeq() != null)
                    ? ("/web publish #" + task.getTaskSeq() + "（或直接回复 /web publish）")
                    : "/web publish";

            if (ctx.isGroup()) {
                String reply = baseText
                        + "\n\n" + seqTag + "预览版本 v" + ver + " 已就绪（尚未发布）。\n"
                        + "已绑定成员回复 " + publishHint + " 即可一键发布获取全群免登访问链接！";
                safeReplyText(ctx.adapter(), ctx.inbound(), reply);
            } else {
                String workbenchUrl = resolvePublicBaseUrl() + "/c/" + result.conversationId();
                String reply = baseText
                        + "\n\n" + seqTag + "预览版本 v" + ver + " 已就绪（尚未发布）。\n"
                        + "直接回复 " + publishHint + " 即可一键发布获取免登公开链接；\n"
                        + "工作台预览与编辑：" + workbenchUrl;
                safeReplyText(ctx.adapter(), ctx.inbound(), reply);
            }

            String taskTitle = resolveTaskDisplayTitle(task, null, "网页应用");
            String summary = "预览版 v" + ver + " 已就绪（尚未发布）";
            String milestoneNote = formatMilestonePrefix(task, "网页应用") + taskTitle + " " + summary;
            writeBackMilestoneToTrunk(
                    ctx, initialTrunkConv, task, result.conversationId(),
                    ChannelTaskStatusEnum.PREVIEW, null, summary, null, milestoneNote);
            return;
        }
        safeReplyText(ctx.adapter(), ctx.inbound(), baseText);
    }

    private void deliverPptResult(
            WindowContext ctx,
            ConversationDTO initialTrunkConv,
            ChannelTaskPO task,
            TurnCompletionResult result) {
        String stage = result.pptStageInTurn() != null ? result.pptStageInTurn().trim() : "";
        if ("outline".equalsIgnoreCase(stage)) {
            PptDeckPO deck = pptDeckManager.findByConversationId(result.conversationId());
            String seqPrefix = (task != null && task.getTaskSeq() != null)
                    ? ("【任务 #" + task.getTaskSeq() + "】\n")
                    : "";
            if (deck != null && deck.getOutlineJson() != null) {
                safeReplyText(ctx.adapter(), ctx.inbound(), seqPrefix + PptOutlineFormatter.formatForIm(deck));
            } else {
                String fallback = StringUtils.hasText(result.assistantText())
                        ? result.assistantText()
                        : "PPT 大纲已生成，请回复「确认」开始生成完整演示文稿。";
                safeReplyText(ctx.adapter(), ctx.inbound(), seqPrefix + fallback);
            }

            String deckTitle = resolveDeckTitle(deck, task);
            int slideCount = (deck != null && deck.getOutlineJson() != null && deck.getOutlineJson().getSlides() != null)
                    ? deck.getOutlineJson().getSlides().size()
                    : 0;
            String summary = slideCount > 0
                    ? ("《" + deckTitle + "》大纲已生成（共 " + slideCount + " 页），待确认")
                    : ("《" + deckTitle + "》大纲已生成，待确认");
            String milestoneNote = formatMilestonePrefix(task, "PPT") + summary;
            writeBackMilestoneToTrunk(
                    ctx, initialTrunkConv, task, result.conversationId(),
                    ChannelTaskStatusEnum.OUTLINE_DRAFT, deckTitle, summary, null, milestoneNote);
            return;
        }

        if ("ready".equalsIgnoreCase(stage) && result.pptArtifactIdInTurn() != null) {
            deliverReadyPptFile(ctx, initialTrunkConv, task, result.conversationId(), result.pptArtifactIdInTurn());
            return;
        }

        String text = StringUtils.hasText(result.assistantText()) ? result.assistantText() : "处理完成。";
        safeReplyText(ctx.adapter(), ctx.inbound(), text);
    }

    private void deliverReadyPptFile(
            WindowContext ctx,
            ConversationDTO initialTrunkConv,
            ChannelTaskPO task,
            Long conversationId,
            Long artifactId) {
        String publicBaseUrl = resolvePublicBaseUrl();
        String secret = ArtifactDownloadSignUtils.resolveEffectiveSecret(
                properties.getChannel().getDownloadSignSecret(),
                jwtUtils.getEffectiveSecretRaw());
        String pathFilename = "deck-" + artifactId + ".pptx";
        String signedUrl = ArtifactDownloadSignUtils.buildPublicDownloadUrl(
                publicBaseUrl,
                artifactId,
                pathFilename,
                properties.getChannel().getDownloadSignTtlSeconds(),
                secret);

        boolean adapterPrefersPublicUrl = ctx.adapter().prefersPublicFileUrl(signedUrl);

        String displayFilename = pathFilename;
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
                logger.warn("读取 PPT 产物字节流失败（将仅下发 HMAC 签名直链），artifactId={}, error={}",
                        artifactId, e.getMessage());
            }
        }

        if (adapterPrefersPublicUrl || (fileBytes != null && fileBytes.length > 0)) {
            try {
                ctx.adapter().sendFileReply(ChannelFileReplyParam.builder()
                        .reply(ChannelOutboundReplyDTO.fromInbound(ctx.inbound(), ""))
                        .filename(displayFilename)
                        .fileBytes(fileBytes)
                        .publicSignedUrl(signedUrl)
                        .contentType(contentType)
                        .build());
            } catch (Exception e) {
                logger.warn("通过 IM 渠道直传 .pptx 失败（将降级附带签名下载直链），channel={}, artifactId={}, error={}",
                        ctx.inbound().getChannelType().getCode(), artifactId, e.getMessage());
            }
        }

        StringBuilder summaryBuf = new StringBuilder(256);
        if (task != null && task.getTaskSeq() != null) {
            summaryBuf.append("【任务 #").append(task.getTaskSeq()).append("】");
        }
        summaryBuf.append("PPT 已生成完毕！\n下载链接：").append(signedUrl);
        if (!ctx.isGroup() && conversationId != null) {
            summaryBuf.append("\n工作台在线精修：").append(publicBaseUrl).append("/c/").append(conversationId);
        }
        safeReplyText(ctx.adapter(), ctx.inbound(), summaryBuf.toString());

        String taskTitle = resolveTaskDisplayTitle(task, null, "演示文稿");
        String taskSummary = "《" + taskTitle + "》已导出 .pptx";
        String milestoneNote = formatMilestonePrefix(task, "PPT 已完成")
                + taskSummary + "，下载链接：" + signedUrl;
        writeBackMilestoneToTrunk(
                ctx, initialTrunkConv, task, conversationId,
                ChannelTaskStatusEnum.READY, null, taskSummary, signedUrl, milestoneNote);
    }

    /**
     * 里程碑双向回流：更新 {@code channel_task} + 写入主干消息流 + 主干空闲时直写 {@code AgentState} 并驱逐缓存
     * （主干忙碌时暂存 Redis {@code channel:trunk:pending:{trunkConvId}} 由下次 Chat 自动排空）。
     */
    private void writeBackMilestoneToTrunk(
            WindowContext ctx,
            ConversationDTO initialTrunkConv,
            ChannelTaskPO task,
            Long branchConvId,
            ChannelTaskStatusEnum newStatus,
            String updatedTitle,
            String latestSummary,
            String publicUrl,
            String milestoneNote) {
        try {
            ChannelTaskPO freshTask = branchConvId != null
                    ? channelTaskManager.findByConversationId(branchConvId)
                    : null;
            ChannelTaskPO targetTask = task != null ? task : freshTask;
            if (targetTask != null && targetTask.getId() != null) {
                channelTaskManager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                        .taskId(targetTask.getId())
                        .status(newStatus != null ? newStatus.getCode() : null)
                        .title(StringUtils.hasText(updatedTitle) ? updatedTitle.trim() : null)
                        .latestSummary(latestSummary)
                        .publicUrl(publicUrl)
                        .build());
            }

            if (!StringUtils.hasText(milestoneNote)) {
                return;
            }
            if (freshTask != null && Boolean.TRUE.equals(freshTask.getArchived())) {
                logger.debug("分支任务已被 /new 归档，跳过向新主干回流里程碑：branchConvId={}", branchConvId);
                return;
            }

            String fallbackTrunkTopic = resolveTaskDisplayTitle(targetTask, updatedTitle, milestoneNote);
            ConversationDTO trunkConv = resolveCurrentTrunkForWriteBack(ctx, initialTrunkConv, fallbackTrunkTopic);
            if (trunkConv == null || trunkConv.getId() == null) {
                return;
            }

            turnPersistenceManager.insertMilestoneNoteMessage(trunkConv.getId(), milestoneNote);

            if (!turnPersistenceManager.hasActiveTurn(trunkConv.getId())) {
                if (StringUtils.hasText(trunkConv.getSessionId())) {
                    agentStateManager.appendSummaryNote(ctx.agentUserKey(), trunkConv.getSessionId(), milestoneNote);
                    harnessAgentExecutor.evictStateCache(AgentModeEnum.CHAT, ctx.agentUserKey(), trunkConv.getSessionId());
                }
            } else {
                enqueuePendingTrunkNote(trunkConv.getId(), milestoneNote);
            }
        } catch (Exception e) {
            logger.warn("分支里程碑回流主干失败（已捕获不中断 IM 交付）：branchConvId={}, error={}",
                    branchConvId, e.getMessage());
        }
    }

    private ConversationDTO resolveCurrentTrunkForWriteBack(
            WindowContext ctx,
            ConversationDTO initialTrunkConv,
            String fallbackTopic) {
        ConversationDTO existing = findBoundTrunkConversation(ctx);
        if (existing != null) {
            return existing;
        }
        if (initialTrunkConv != null) {
            return initialTrunkConv;
        }
        // 首条消息即为 /ppt 或 /web（尚未建立常驻主干）时，在窗口串行锁保护下懒创建并绑定主干，确保首条里程碑不丢失
        String lockKey = RedisKeyConstant.buildChannelChatLockKey(
                ctx.window().getChannelType(),
                ctx.window().getAppId(),
                ctx.window().getChatScope(),
                ctx.window().getExternalChatId());
        String lockToken = UUID.randomUUID().toString();
        boolean locked = acquireChatLock(lockKey, lockToken);
        if (!locked) {
            return findBoundTrunkConversation(ctx);
        }
        try {
            ConversationDTO doubleChecked = findBoundTrunkConversation(ctx);
            if (doubleChecked != null) {
                return doubleChecked;
            }
            return ensureTrunkConversation(ctx, null, fallbackTopic);
        } finally {
            releaseChatLock(lockKey, lockToken);
        }
    }

    private ConversationDTO findBoundTrunkConversation(WindowContext ctx) {
        try {
            ChannelConversationBindingPO latestBinding = channelBindingManager.findChatBinding(
                    ChannelChatBindingParam.builder()
                            .channelType(ctx.window().getChannelType())
                            .appId(ctx.window().getAppId())
                            .chatScope(ctx.window().getChatScope())
                            .externalChatId(ctx.window().getExternalChatId())
                            .build());
            if (latestBinding != null && latestBinding.getTrunkConversationId() != null) {
                return conversationService.findOwnedConversation(ctx.ownerUserId(), latestBinding.getTrunkConversationId());
            }
        } catch (BusinessException be) {
            logger.debug("回流时主干会话不可用，将回退初始主干引用或按需懒建：{}", be.getMessage());
        }
        return null;
    }

    private void enqueuePendingTrunkNote(Long trunkConvId, String noteText) {
        StringRedisTemplate redis = getRedisOrNull();
        if (redis == null) {
            return;
        }
        ListOperations<String, String> listOps = redis.opsForList();
        if (listOps == null) {
            return;
        }
        String pendingKey = RedisKeyConstant.buildChannelTrunkPendingNotesKey(trunkConvId);
        listOps.rightPush(pendingKey, noteText);
        redis.expire(pendingKey, Duration.ofHours(TRUNK_PENDING_NOTES_TTL_HOURS));
    }

    private void drainPendingTrunkNotes(ConversationDTO trunkConv, String agentUserKey) {
        if (trunkConv == null || trunkConv.getId() == null || !StringUtils.hasText(trunkConv.getSessionId())) {
            return;
        }
        StringRedisTemplate redis = getRedisOrNull();
        if (redis == null) {
            return;
        }
        ListOperations<String, String> listOps = redis.opsForList();
        if (listOps == null) {
            return;
        }
        String pendingKey = RedisKeyConstant.buildChannelTrunkPendingNotesKey(trunkConv.getId());
        boolean drainedAny = false;
        try {
            for (int i = 0; i < MAX_PENDING_NOTES_DRAIN; i++) {
                String note = listOps.leftPop(pendingKey);
                if (note == null) {
                    break;
                }
                if (StringUtils.hasText(note)) {
                    agentStateManager.appendSummaryNote(agentUserKey, trunkConv.getSessionId(), note);
                    drainedAny = true;
                }
            }
            if (drainedAny) {
                harnessAgentExecutor.evictStateCache(AgentModeEnum.CHAT, agentUserKey, trunkConv.getSessionId());
            }
        } catch (Exception e) {
            logger.warn("排空主干待回流里程碑摘要异常（放行对话）：trunkConvId={}, error={}",
                    trunkConv.getId(), e.getMessage());
        }
    }

    private boolean resolveClarifyReplyIfPending(
            WindowContext ctx,
            TrunkState trunkState,
            List<ChannelTaskPO> recentTasks) {
        StringRedisTemplate redis = getRedisOrNull();
        if (redis == null) {
            return false;
        }
        ValueOperations<String, String> ops = redis.opsForValue();
        if (ops == null) {
            return false;
        }

        String clarifyKey = buildClarifyKey(ctx);
        String rawJson;
        try {
            rawJson = ops.get(clarifyKey);
        } catch (Exception e) {
            logger.warn("读取 CLARIFY 待确认状态失败：{}", e.getMessage());
            return false;
        }
        if (!StringUtils.hasText(rawJson)) {
            return false;
        }

        String replyText = ctx.inbound().getTextContent() != null ? ctx.inbound().getTextContent().trim() : "";
        if (replyText.startsWith("/")) {
            deleteRedisKeyQuietly(redis, clarifyKey);
            return false;
        }

        PendingClarifyState state;
        try {
            state = jackson2.readValue(rawJson, PendingClarifyState.class);
        } catch (Exception e) {
            deleteRedisKeyQuietly(redis, clarifyKey);
            return false;
        }
        if (state == null || state.candidateSeqs() == null || state.candidateSeqs().isEmpty()) {
            deleteRedisKeyQuietly(redis, clarifyKey);
            return false;
        }

        Integer selectedSeq = matchClarifyCandidate(replyText, state.candidateSeqs(), recentTasks);
        deleteRedisKeyQuietly(redis, clarifyKey);
        if (selectedSeq == null) {
            return false;
        }

        ChannelTaskPO targetTask = findTaskBySeq(ctx.window(), recentTasks, selectedSeq);
        if (targetTask == null) {
            safeReplyText(ctx.adapter(), ctx.inbound(), "未找到任务 #" + selectedSeq + "，请发送 /tasks 查看最新任务列表。");
            return true;
        }

        if (ChannelIntentActionEnum.PUBLISH_WEB_APP.matches(state.originalAction())
                && AgentModeEnum.WEB_APP.matches(targetTask.getMode())) {
            publishWebAppTask(ctx, trunkState, targetTask, null);
            return true;
        }

        AgentModeEnum taskMode = AgentModeEnum.fromCode(targetTask.getMode()).orElse(AgentModeEnum.PPT);
        if (!checkGroupBranchLimit(ctx, taskMode)) {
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
            safeReplyText(ctx.adapter(), ctx.inbound(), "请发送 /tasks 查看当前任务列表，并用 #编号 指明你要操作的任务。");
            return;
        }

        List<ChannelTaskPO> candidateTasks = new ArrayList<>();
        boolean allWebApp = true;
        for (Integer seq : candidates) {
            ChannelTaskPO t = findTaskBySeq(ctx.window(), recentTasks, seq);
            if (t != null) {
                candidateTasks.add(t);
                if (!AgentModeEnum.WEB_APP.matches(t.getMode())) {
                    allWebApp = false;
                }
            }
        }
        if (candidateTasks.size() < 2) {
            safeReplyText(ctx.adapter(), ctx.inbound(), "请发送 /tasks 查看当前任务列表，并用 #编号 指明你要操作的任务。");
            return;
        }

        String originalAction = (allWebApp && looksLikePublishRequest(originalText))
                ? ChannelIntentActionEnum.PUBLISH_WEB_APP.getCode()
                : ChannelIntentActionEnum.CONTINUE_TASK.getCode();
        saveClarifyState(ctx, new PendingClarifyState(originalText, originalAction, candidates));

        int ttlSeconds = Math.max(MIN_CLARIFY_TTL_SECONDS, properties.getChannel().getRouter().getClarifyTtlSeconds());
        String question = StringUtils.hasText(decision.clarifyQuestion())
                ? decision.clarifyQuestion().trim()
                : "当前有多个候选任务，请问你要操作哪一个？";
        StringBuilder reply = new StringBuilder(256);
        reply.append(question)
                .append("（").append(ttlSeconds).append(" 秒内直接回复编号如 #")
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
        safeReplyText(ctx.adapter(), ctx.inbound(), reply.toString().trim());
    }

    private void saveClarifyState(WindowContext ctx, PendingClarifyState state) {
        StringRedisTemplate redis = getRedisOrNull();
        if (redis == null) {
            return;
        }
        ValueOperations<String, String> ops = redis.opsForValue();
        if (ops == null) {
            return;
        }
        try {
            int ttl = Math.max(MIN_CLARIFY_TTL_SECONDS, properties.getChannel().getRouter().getClarifyTtlSeconds());
            String json = jackson2.writeValueAsString(state);
            ops.set(buildClarifyKey(ctx), json, Duration.ofSeconds(ttl));
        } catch (Exception e) {
            logger.warn("保存 CLARIFY 待确认状态失败：{}", e.getMessage());
        }
    }

    private void clearClarifyState(WindowContext ctx) {
        StringRedisTemplate redis = getRedisOrNull();
        if (redis != null) {
            deleteRedisKeyQuietly(redis, buildClarifyKey(ctx));
        }
    }

    private String buildClarifyKey(WindowContext ctx) {
        return RedisKeyConstant.buildChannelClarifyKey(
                ctx.window().getChannelType(),
                ctx.window().getAppId(),
                ctx.window().getChatScope(),
                ctx.window().getExternalChatId(),
                safePart(ctx.inbound().getExternalUserId()));
    }

    private static Integer matchClarifyCandidate(
            String replyText,
            List<Integer> candidateSeqs,
            List<ChannelTaskPO> recentTasks) {
        if (!StringUtils.hasText(replyText)) {
            return null;
        }
        String trimmed = replyText.trim();
        Integer explicit = ChannelCommandRouter.parseExplicitTaskSeq(trimmed);
        if (explicit != null && candidateSeqs.contains(explicit)) {
            return explicit;
        }
        Matcher bareMatcher = CLARIFY_BARE_SEQ_PATTERN.matcher(trimmed);
        if (bareMatcher.matches()) {
            try {
                int seq = Integer.parseInt(bareMatcher.group(1));
                if (candidateSeqs.contains(seq)) {
                    return seq;
                }
            } catch (NumberFormatException ignored) {
                // ignore
            }
        }
        if (trimmed.length() >= 2 && recentTasks != null) {
            String lower = trimmed.toLowerCase(Locale.ROOT);
            Integer uniqueMatch = null;
            for (Integer seq : candidateSeqs) {
                for (ChannelTaskPO task : recentTasks) {
                    if (task != null && seq.equals(task.getTaskSeq()) && StringUtils.hasText(task.getTitle())) {
                        String titleLower = task.getTitle().trim().toLowerCase(Locale.ROOT);
                        if (titleLower.contains(lower) || lower.contains(titleLower)) {
                            if (uniqueMatch != null) {
                                return null;
                            }
                            uniqueMatch = seq;
                        }
                    }
                }
            }
            return uniqueMatch;
        }
        return null;
    }

    private TrunkState loadOrHealTrunkState(WindowContext ctx) {
        ChannelConversationBindingPO binding = channelBindingManager.findChatBinding(ChannelChatBindingParam.builder()
                .channelType(ctx.window().getChannelType())
                .appId(ctx.window().getAppId())
                .chatScope(ctx.window().getChatScope())
                .externalChatId(ctx.window().getExternalChatId())
                .build());
        if (binding == null) {
            return new TrunkState(null, null, null);
        }

        if (binding.getTrunkConversationId() != null) {
            try {
                ConversationDTO trunk = conversationService.findOwnedConversation(
                        ctx.ownerUserId(), binding.getTrunkConversationId());
                return new TrunkState(binding, trunk, null);
            } catch (BusinessException be) {
                if (be.getErrorCode() == ErrorCodeEnum.NOT_FOUND || be.getErrorCode() == ErrorCodeEnum.FORBIDDEN) {
                    logger.info("检测到 IM 常驻主干会话悬挂指针（已在 Web 端删除或换主），自动清理自愈：bindingId={}, convId={}",
                            binding.getId(), binding.getTrunkConversationId());
                    channelBindingManager.clearTrunkConversation(binding.getId());
                    return new TrunkState(binding, null, null);
                }
                throw be;
            }
        }

        // 兼容迁移旧版仅写入 activeConversationId 的窗口行
        if (binding.getActiveConversationId() != null) {
            try {
                ConversationDTO legacy = conversationService.findOwnedConversation(
                        ctx.ownerUserId(), binding.getActiveConversationId());
                if (AgentModeEnum.CHAT.matches(legacy.getMode())) {
                    channelBindingManager.upsertTrunkBinding(ChannelChatBindingParam.builder()
                            .channelType(ctx.window().getChannelType())
                            .appId(ctx.window().getAppId())
                            .chatScope(ctx.window().getChatScope())
                            .externalChatId(ctx.window().getExternalChatId())
                            .ownerUserId(ctx.ownerUserId())
                            .trunkConversationId(legacy.getId())
                            .activeConversationId(legacy.getId())
                            .build());
                    return new TrunkState(binding, legacy, null);
                }
                return new TrunkState(binding, null, legacy);
            } catch (BusinessException be) {
                if (be.getErrorCode() == ErrorCodeEnum.NOT_FOUND || be.getErrorCode() == ErrorCodeEnum.FORBIDDEN) {
                    logger.info("检测到旧版 IM 活跃会话悬挂指针，自动清理自愈：bindingId={}, convId={}",
                            binding.getId(), binding.getActiveConversationId());
                    channelBindingManager.clearTrunkConversation(binding.getId());
                    return new TrunkState(binding, null, null);
                }
                throw be;
            }
        }

        return new TrunkState(binding, null, null);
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
                .activeConversationId(created.getId())
                .build());
        return created;
    }

    private void resetWindowTrunkAndTasks(WindowContext ctx, TrunkState trunkState) {
        if (trunkState != null && trunkState.binding() != null && trunkState.binding().getId() != null) {
            channelBindingManager.clearTrunkConversation(trunkState.binding().getId());
        }
        channelTaskManager.archiveWindowTasks(ctx.window());
        safeReplyText(ctx.adapter(), ctx.inbound(),
                "已开启新对话，请直接发送你的问题，或发送 /ppt <主题>、/web <需求>。");
    }

    private ChannelCommandDecision routeFastPathWithOutlineHint(
            String rawText,
            ChannelTaskPO uniqueOutlineTask,
            ConversationDTO legacyBranchConv) {
        if (uniqueOutlineTask != null) {
            ConversationDTO hintConv = new ConversationDTO();
            hintConv.setId(uniqueOutlineTask.getConversationId());
            hintConv.setMode(AgentModeEnum.PPT.getCode());
            return commandRouter.route(
                    rawText,
                    hintConv,
                    PptStageEnum.OUTLINE.getCode(),
                    PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        }
        if (legacyBranchConv != null && AgentModeEnum.PPT.matches(legacyBranchConv.getMode())) {
            PptDeckPO legacyDeck = pptDeckManager.findByConversationId(legacyBranchConv.getId());
            if (legacyDeck != null && PptDeckStatusEnum.OUTLINE_DRAFT.matches(legacyDeck.getStatus())) {
                return commandRouter.route(rawText, legacyBranchConv, legacyDeck.getStage(), legacyDeck.getStatus());
            }
        }
        return commandRouter.route(rawText, null, null, null);
    }

    private ChannelTaskPO findUniqueRecentOutlineDraftTask(List<ChannelTaskPO> recentTasks) {
        if (recentTasks == null || recentTasks.isEmpty()) {
            return null;
        }
        int stickyMinutes = Math.max(1, properties.getChannel().getRouter().getOutlineStickyMinutes());
        OffsetDateTime cutoff = OffsetDateTime.now().minusMinutes(stickyMinutes);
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

    private boolean hasAnyOutlineDraft(List<ChannelTaskPO> recentTasks, ConversationDTO legacyBranchConv) {
        if (recentTasks != null) {
            for (ChannelTaskPO task : recentTasks) {
                if (task != null && !Boolean.TRUE.equals(task.getArchived())
                        && AgentModeEnum.PPT.matches(task.getMode())
                        && ChannelTaskStatusEnum.OUTLINE_DRAFT.matches(task.getStatus())) {
                    return true;
                }
            }
        }
        if (legacyBranchConv != null && AgentModeEnum.PPT.matches(legacyBranchConv.getMode())) {
            PptDeckPO deck = pptDeckManager.findByConversationId(legacyBranchConv.getId());
            return deck != null && PptDeckStatusEnum.OUTLINE_DRAFT.matches(deck.getStatus());
        }
        return false;
    }

    private List<ChatMessagePO> loadRecentTrunkMessagesForRouter(ConversationDTO trunkConv) {
        if (trunkConv == null || trunkConv.getId() == null) {
            return List.of();
        }
        int limit = Math.min(ROUTER_TRUNK_CONTEXT_CAP,
                Math.max(1, properties.getChannel().getRouter().getTrunkInlineMessages()));
        return turnPersistenceManager.listRecentMessages(trunkConv.getId(), limit);
    }

    private ChannelTaskPO findTaskBySeq(
            ChannelTaskWindowParam window,
            List<ChannelTaskPO> recentTasks,
            Integer taskSeq) {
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

    private static ChannelTaskPO findLatestTaskByMode(List<ChannelTaskPO> recentTasks, AgentModeEnum mode) {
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

    private boolean checkGroupBranchLimit(WindowContext ctx, AgentModeEnum mode) {
        if (!ctx.isGroup()) {
            return true;
        }
        if (mode == AgentModeEnum.PPT) {
            if (!checkAndIncrementGroupLimit(
                    GroupLimitKind.PPT, ctx.inbound().getChannelType().getCode(), ctx.bindingChatId())) {
                safeReplyText(ctx.adapter(), ctx.inbound(), "本群本小时 PPT 生成次数已达上限，请稍后再试。");
                return false;
            }
            return true;
        }
        if (mode == AgentModeEnum.WEB_APP) {
            if (!checkAndIncrementGroupLimit(
                    GroupLimitKind.WEB, ctx.inbound().getChannelType().getCode(), ctx.bindingChatId())) {
                safeReplyText(ctx.adapter(), ctx.inbound(), "本群本小时网页应用构建次数已达上限，请稍后再试。");
                return false;
            }
            return true;
        }
        return true;
    }

    private void replyBareTaskSeqUsageHint(WindowContext ctx, ChannelTaskPO task) {
        boolean isWebApp = AgentModeEnum.WEB_APP.matches(task.getMode());
        String modeLabel = isWebApp ? "网页应用" : "PPT";
        String title = resolveTaskDisplayTitle(task, null, "未命名任务");
        String hint = isWebApp
                ? "请在 #" + task.getTaskSeq() + " 后附上修改需求（例如：#" + task.getTaskSeq()
                        + " 把主按钮改成暖橙色），或发送 /web publish #" + task.getTaskSeq() + " 一键发布。"
                : "请在 #" + task.getTaskSeq() + " 后附上修改需求（例如：#" + task.getTaskSeq()
                        + " 换成深蓝科技主题），或回复「确认」生成完整 PPT。";
        safeReplyText(ctx.adapter(), ctx.inbound(),
                "已定位任务 #" + task.getTaskSeq() + " [" + modeLabel + "] " + title + "。\n" + hint);
    }

    private void replyGroupUnboundPermissionDenied(WindowContext ctx, String featureName, String actionDesc) {
        safeReplyText(ctx.adapter(), ctx.inbound(),
                ctx.boundAccountDisabled()
                        ? "你绑定的 Epsilon 账号当前已停用或不可用，暂无法使用" + featureName + "，请联系管理员。"
                        : "群聊" + actionDesc + "需先绑定 Epsilon 账号：\n"
                                + "请打开 " + resolvePublicBaseUrl() + " 个人中心 → 账号安全获取 8 位绑定码，然后在此回复 /bind <绑定码>。");
    }

    private void replyOutlineProtectionForUnbound(WindowContext ctx) {
        safeReplyText(ctx.adapter(), ctx.inbound(),
                ctx.boundAccountDisabled()
                        ? "你绑定的 Epsilon 账号当前已停用或不可用，暂无法操作群聊 PPT，请联系管理员。"
                        : "当前群正处于 PPT 大纲确认中，请先回复 /bind <绑定码> 绑定账号参与协作，或由已绑定成员发送 /new 切回普通对话。");
    }

    private void markTaskFailedSilently(ChannelTaskPO task, Long convId, String reason) {
        try {
            ChannelTaskPO target = task != null ? task : channelTaskManager.findByConversationId(convId);
            if (target != null && target.getId() != null) {
                channelTaskManager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                        .taskId(target.getId())
                        .status(ChannelTaskStatusEnum.FAILED.getCode())
                        .latestSummary(reason)
                        .build());
            }
        } catch (Exception e) {
            logger.debug("更新失败任务状态时忽略异常：{}", e.getMessage());
        }
    }

    private void handleBindCommand(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            ChannelChatScopeEnum scope,
            String codeArg) {

        if (!StringUtils.hasText(codeArg)) {
            safeReplyText(adapter, inbound,
                    "请在 /bind 后附上 8 位绑定码，例如：/bind A7K9P2M4\n"
                            + "获取方式：登录 " + resolvePublicBaseUrl() + " → 个人中心 → 账号安全 → 生成绑定码。");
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
            String displayName = StringUtils.hasText(res.nickname()) ? res.nickname().trim() : "Epsilon 用户";
            String reply;
            if (res.switchedFromPrevious()) {
                reply = "已成功切换绑定至 Epsilon 账号「" + displayName + "」。";
            } else if (scope == ChannelChatScopeEnum.GROUP) {
                reply = "已成功绑定 Epsilon 账号「" + displayName + "」，现在可以在群内直接自然语言或使用 /ppt、/web 协同创作！";
            } else {
                reply = "已成功绑定 Epsilon 账号「" + displayName + "」，现在可以直接对话，或发送 /ppt <主题>、/web <需求>！";
            }
            safeReplyText(adapter, inbound, reply);
        } catch (BusinessException be) {
            safeReplyText(adapter, inbound, be.getMessage() != null ? be.getMessage() : "绑定码无效或已过期，请重新获取。");
        }
    }

    private boolean acquireEventDedup(ChannelInboundMessageDTO inbound) {
        if (!StringUtils.hasText(inbound.getEventId())) {
            return true;
        }
        StringRedisTemplate redis = getRedisOrNull();
        if (redis == null) {
            return true;
        }
        try {
            ValueOperations<String, String> ops = redis.opsForValue();
            if (ops == null) {
                return true;
            }
            String key = RedisKeyConstant.buildChannelEventDedupKey(
                    inbound.getChannelType().getCode(), inbound.getEventId().trim());
            int ttl = Math.max(MIN_DEDUP_TTL_SECONDS, properties.getChannel().getEventDedupTtlSeconds());
            Boolean ok = ops.setIfAbsent(key, "1", Duration.ofSeconds(ttl));
            return !Boolean.FALSE.equals(ok);
        } catch (Exception e) {
            logger.warn("IM 事件 Redis 去重异常（放行处理）：{}", e.getMessage());
            return true;
        }
    }

    private boolean acquireChatLock(String lockKey, String lockToken) {
        StringRedisTemplate redis = getRedisOrNull();
        if (redis == null) {
            return true;
        }
        ValueOperations<String, String> ops = redis.opsForValue();
        if (ops == null) {
            return true;
        }
        int ttl = Math.max(MIN_CHAT_LOCK_TTL_SECONDS, properties.getChannel().getChatLockTtlSeconds());
        for (int attempt = 0; attempt < LOCK_MAX_ATTEMPTS; attempt++) {
            try {
                Boolean ok = ops.setIfAbsent(lockKey, lockToken, Duration.ofSeconds(ttl));
                if (Boolean.TRUE.equals(ok)) {
                    return true;
                }
            } catch (Exception e) {
                logger.warn("获取 IM 窗口串行锁异常（降级放行）：key={}, error={}", lockKey, e.getMessage());
                return true;
            }
            if (attempt + 1 < LOCK_MAX_ATTEMPTS) {
                try {
                    Thread.sleep(LOCK_RETRY_SLEEP_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }

    private void releaseChatLock(String lockKey, String lockToken) {
        StringRedisTemplate redis = getRedisOrNull();
        if (redis == null) {
            return;
        }
        try {
            redis.execute(RELEASE_CHAT_LOCK_SCRIPT, List.of(lockKey), lockToken);
        } catch (Exception e) {
            logger.warn("释放 IM 窗口串行锁异常：key={}, error={}", lockKey, e.getMessage());
        }
    }

    private boolean checkAndIncrementGroupLimit(GroupLimitKind kind, String channelCode, String groupId) {
        int limit = switch (kind) {
            case PPT -> properties.getChannel().getGroupHourlyPptLimit();
            case WEB -> properties.getChannel().getGroupHourlyWebLimit();
            case CHAT -> properties.getChannel().getGroupHourlyChatLimit();
        };
        if (limit <= 0) {
            return true;
        }
        StringRedisTemplate redis = getRedisOrNull();
        if (redis == null) {
            return true;
        }
        try {
            ValueOperations<String, String> ops = redis.opsForValue();
            if (ops == null) {
                return true;
            }
            String hourBucket = HOUR_BUCKET_FORMATTER.format(OffsetDateTime.now());
            String key = switch (kind) {
                case PPT -> RedisKeyConstant.buildChannelGroupPptLimitKey(hourBucket, channelCode, groupId);
                case WEB -> RedisKeyConstant.buildChannelGroupWebLimitKey(hourBucket, channelCode, groupId);
                case CHAT -> RedisKeyConstant.buildChannelGroupChatLimitKey(hourBucket, channelCode, groupId);
            };
            Long count = ops.increment(key);
            if (count != null && count == 1L) {
                redis.expire(key, Duration.ofHours(GROUP_RATE_LIMIT_TTL_HOURS));
            }
            return count == null || count <= limit;
        } catch (Exception e) {
            logger.warn("检查 IM 群聊小时频控异常（降级放行）：{}", e.getMessage());
            return true;
        }
    }

    private String toAbsolutePublicUrl(String pathOrUrl) {
        if (!StringUtils.hasText(pathOrUrl)) {
            return resolvePublicBaseUrl();
        }
        String trimmed = pathOrUrl.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        return resolvePublicBaseUrl() + (trimmed.startsWith("/") ? trimmed : "/" + trimmed);
    }

    private static Integer parsePublishVersion(String rawArg) {
        if (!StringUtils.hasText(rawArg)) {
            return null;
        }
        String cleaned = rawArg.trim();
        if (cleaned.startsWith("v") || cleaned.startsWith("V")) {
            cleaned = cleaned.substring(1).trim();
        }
        if (cleaned.isEmpty()) {
            return null;
        }
        try {
            int version = Integer.parseInt(cleaned);
            return version > 0 ? version : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer parseLeadingExplicitTaskSeq(String rawText) {
        if (!StringUtils.hasText(rawText)) {
            return null;
        }
        Matcher matcher = LEADING_TASK_SEQ_PATTERN.matcher(rawText);
        if (!matcher.find()) {
            return null;
        }
        try {
            int seq = Integer.parseInt(matcher.group(1));
            return seq > 0 ? seq : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String stripLeadingTaskSeq(String rawText) {
        if (!StringUtils.hasText(rawText)) {
            return "";
        }
        return LEADING_TASK_SEQ_PATTERN.matcher(rawText).replaceFirst("").trim();
    }

    private static String stripTaskSeqTokens(String rawArg) {
        if (!StringUtils.hasText(rawArg)) {
            return "";
        }
        return INLINE_TASK_SEQ_TOKEN_PATTERN.matcher(rawArg).replaceAll("").trim();
    }

    private static boolean looksLikePublishRequest(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("发布") || lower.contains("上线") || lower.contains("publish");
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

    private static String formatMilestonePrefix(ChannelTaskPO task, String label) {
        if (task != null && task.getTaskSeq() != null) {
            return "[任务 #" + task.getTaskSeq() + " " + label + "] ";
        }
        return "[" + label + "] ";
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

    private static String resolveTaskDisplayTitle(ChannelTaskPO task, String fallbackConvTitle, String defaultTitle) {
        if (task != null && StringUtils.hasText(task.getTitle())) {
            return task.getTitle().trim();
        }
        if (StringUtils.hasText(fallbackConvTitle)) {
            return fallbackConvTitle.trim();
        }
        return defaultTitle;
    }

    private static void deleteRedisKeyQuietly(StringRedisTemplate redis, String key) {
        try {
            redis.delete(key);
        } catch (Exception ignored) {
            // ignore cleanup failure
        }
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

    private void safeReplyText(ChannelAdapterStrategy adapter, ChannelInboundMessageDTO inbound, String text) {
        try {
            adapter.sendTextReply(ChannelOutboundReplyDTO.fromInbound(inbound, text));
        } catch (Exception e) {
            logger.warn("发送 IM 回复失败（已捕获不中断主流程）：channel={}, scope={}, msgId={}, error={}",
                    inbound.getChannelType().getCode(),
                    inbound.getChatScope() != null ? inbound.getChatScope().getCode() : "unknown",
                    inbound.getMessageId(),
                    e.getMessage());
        }
    }

    private String buildHelpText(ChannelChatScopeEnum scope) {
        String baseUrl = resolvePublicBaseUrl();
        if (scope == ChannelChatScopeEnum.GROUP) {
            return "Epsilon 群聊助手可用指令：\n"
                    + "• 直接 @我 提问：常驻主干连续群聊（无需绑定，后台做 PPT/网页期间照常对话）\n"
                    + "• /ppt <主题> 或自然语言：新建独立 PPT 任务卡（需先 /bind）\n"
                    + "• /web <需求> 或自然语言：新建独立网页应用任务卡（需先 /bind）\n"
                    + "• /tasks（任务列表）：查看本群近期任务编号（#1、#2…），可直接用 #编号 续改\n"
                    + "• /web publish [#编号] [v版本号]：一键发布网页应用获取全群免登公开链接（需先 /bind）\n"
                    + "• /new：重置本群主干对话并归档任务列表\n"
                    + "• /bind <8位绑定码>：绑定或切换 Epsilon 账号\n"
                    + "• /help：查看本帮助\n"
                    + "Web 工作台：" + baseUrl;
        }
        return "Epsilon 私聊助手可用指令：\n"
                + "• 直接发文字：智能对话与自动路由（共享你的个人长期记忆，可直接说做 PPT / 做网页 / 改某任务）\n"
                + "• /ppt <主题>：新建独立 PPT 任务，确认大纲后直传 .pptx 与精修链接\n"
                + "• /web <需求>：新建独立网页应用预览版\n"
                + "• /tasks（任务列表）：查看近期任务编号（#1、#2…），支持 #编号 精准续改或发布\n"
                + "• /web publish [#编号] [v版本号]：一键发布网页应用并获取免登公开链接\n"
                + "• /new：重置对话并归档当前任务列表\n"
                + "• /bind <8位绑定码>：绑定或无缝切换 Epsilon 账号\n"
                + "• /help：查看本帮助\n"
                + "Web 工作台：" + baseUrl;
    }

    private String resolvePublicBaseUrl() {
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

    private StringRedisTemplate getRedisOrNull() {
        return redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
    }

    private static String safePart(String raw) {
        return raw != null ? raw.trim() : "";
    }
}
