package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.channel.router.ChannelCommandDecision;
import com.mcc.webagent.channel.router.ChannelCommandRouter;
import com.mcc.webagent.channel.util.GroupSpeakerLabelUtils;
import com.mcc.webagent.channel.util.PptOutlineFormatter;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelCommandActionEnum;
import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArtifactDownloadSignUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelBindingManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.ChannelBindByCodeParam;
import com.mcc.webagent.model.param.ChannelChatBindingParam;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.ChannelIdentityQueryParam;
import com.mcc.webagent.model.param.CreateChannelConversationParam;
import com.mcc.webagent.model.param.InternalSubmitTurnParam;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.po.ChannelConversationBindingPO;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * IM 多渠道统一入站编排总控服务（飞书 / QQ 机器人共用）：
 * <ol>
 *   <li>Step A：Redis {@code SETNX} 事件幂等去重；</li>
 *   <li>Step B：非文本消息友好降级；</li>
 *   <li>Step C：按聊天窗口短粒度 Redis 串行锁（Lua 原子释放），仅保护会话与轮次提交临界区；</li>
 *   <li>Step D：优先处理 {@code /bind} 与 {@code /help}；</li>
 *   <li>Step E：私聊强制绑定 / 群聊校验独立系统群服务号与 P1 按目标会话模式判权（含群小时频控与 3 级 {@code speakerLabel}）；</li>
 *   <li>Step F：活跃会话加载与 Web 软删 404 悬挂指针自愈 + P2 重任务受理即时占位 ACK；</li>
 *   <li>Step G：异步 {@code TurnCompletionCallback} 按 DM / Group 精准交付文本、权威大纲、{@code .pptx} 原文件与 HMAC 直链。</li>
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
    private static final long GROUP_RATE_LIMIT_TTL_HOURS = 2L;
    private static final int LOCK_MAX_ATTEMPTS = 3;
    private static final long LOCK_RETRY_SLEEP_MS = 50L;

    static final DefaultRedisScript<Long> RELEASE_CHAT_LOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then "
                    + "return redis.call('DEL', KEYS[1]) "
                    + "else return 0 end",
            Long.class);

    private final WebAgentProperties properties;
    private final JwtUtils jwtUtils;
    private final ChannelAdapterExecutor adapterExecutor;
    private final ChannelCommandRouter commandRouter;
    private final ChannelBindService channelBindService;
    private final ChannelBindingManager channelBindingManager;
    private final UserAccountManager userAccountManager;
    private final ConversationService conversationService;
    private final TurnService turnService;
    private final PptDeckManager pptDeckManager;
    private final ArtifactService artifactService;
    private final SiteService siteService;
    private final PublishService publishService;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    private enum GroupLimitKind {
        CHAT,
        PPT,
        WEB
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

        // Step D: 优先处理 /bind 与 /help（无需依赖历史会话）
        ChannelCommandDecision quickDecision = commandRouter.route(inbound.getTextContent(), null, null, null);
        if (quickDecision.action() == ChannelCommandActionEnum.BIND) {
            handleBindCommand(adapter, inbound, appId, scope, quickDecision.argument());
            return;
        }
        if (quickDecision.action() == ChannelCommandActionEnum.HELP) {
            safeReplyText(adapter, inbound, buildHelpText(scope));
            return;
        }

        if (scope == ChannelChatScopeEnum.GROUP) {
            handleGroupMessage(adapter, inbound, appId, bindingChatId);
        } else {
            handleDmMessage(adapter, inbound, appId, bindingChatId);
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
                reply = "已成功绑定 Epsilon 账号「" + displayName + "」，现在可以在群内使用 /ppt 生成演示文稿并协同修改大纲！";
            } else {
                reply = "已成功绑定 Epsilon 账号「" + displayName + "」，现在可以直接对话，或发送 /ppt <主题>、/web <需求>！";
            }
            safeReplyText(adapter, inbound, reply);
        } catch (BusinessException be) {
            safeReplyText(adapter, inbound, be.getMessage() != null ? be.getMessage() : "绑定码无效或已过期，请重新获取。");
        }
    }

    private void handleDmMessage(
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
            return;
        }

        Long ownerUserId = identity.getUserId();
        UserPO activeOwner = resolveActiveUserOrNull(ownerUserId);
        if (activeOwner == null) {
            logger.warn("拦截已停用或失效用户的 IM 私聊请求：channel={}, userId={}, extUserId={}",
                    inbound.getChannelType().getCode(), ownerUserId, inbound.getExternalUserId());
            safeReplyText(adapter, inbound, "你的 Epsilon 账号当前已停用或不可用，请联系管理员处理。");
            return;
        }
        String agentUserKey = String.valueOf(ownerUserId);

        ActiveConversationState convState = loadAndHealActiveConversation(
                inbound.getChannelType(), appId, ChannelChatScopeEnum.DM, bindingChatId, ownerUserId);
        ConversationDTO activeConv = convState.activeConv();
        PptDeckPO activeDeck = convState.activeDeck();

        ChannelCommandDecision decision = commandRouter.route(
                inbound.getTextContent(),
                activeConv,
                activeDeck != null ? activeDeck.getStage() : null,
                activeDeck != null ? activeDeck.getStatus() : null);

        if (decision.action() == ChannelCommandActionEnum.NEW_CHAT) {
            if (convState.binding() != null) {
                channelBindingManager.clearActiveConversation(convState.binding().getId());
            }
            safeReplyText(adapter, inbound, "已开启新对话，请直接发送你的问题，或发送 /ppt <主题>、/web <需求>。");
            return;
        }

        if (decision.action() == ChannelCommandActionEnum.PUBLISH_WEB_APP) {
            handlePublishWebApp(adapter, inbound, ownerUserId, activeConv, decision.argument(), false);
            return;
        }

        ConversationDTO targetConv;
        String userPrompt;
        boolean heavyTask;

        if (decision.action() == ChannelCommandActionEnum.START_PPT) {
            if (!StringUtils.hasText(decision.argument())) {
                safeReplyText(adapter, inbound, "请在 /ppt 后附上演示主题，例如：/ppt 2026 年度工作总结");
                return;
            }
            targetConv = createAndBindConversation(
                    inbound.getChannelType(), appId, ChannelChatScopeEnum.DM, bindingChatId,
                    ownerUserId, AgentModeEnum.PPT, decision.argument(), agentUserKey);
            userPrompt = decision.argument();
            heavyTask = true;
        } else if (decision.action() == ChannelCommandActionEnum.START_WEB_APP) {
            if (!StringUtils.hasText(decision.argument())) {
                safeReplyText(adapter, inbound, "请在 /web 后附上网页需求，例如：/web 做一个极简咖啡店官网");
                return;
            }
            targetConv = createAndBindConversation(
                    inbound.getChannelType(), appId, ChannelChatScopeEnum.DM, bindingChatId,
                    ownerUserId, AgentModeEnum.WEB_APP, decision.argument(), agentUserKey);
            userPrompt = decision.argument();
            heavyTask = true;
        } else {
            if (activeConv == null) {
                targetConv = createAndBindConversation(
                        inbound.getChannelType(), appId, ChannelChatScopeEnum.DM, bindingChatId,
                        ownerUserId, AgentModeEnum.CHAT, decision.rawText(), agentUserKey);
            } else {
                targetConv = activeConv;
            }
            userPrompt = decision.rawText();
            heavyTask = AgentModeEnum.WEB_APP.matches(targetConv.getMode())
                    || AgentModeEnum.PPT.matches(targetConv.getMode());
        }

        submitAndAck(adapter, inbound, ownerUserId, targetConv, userPrompt, null, null, heavyTask);
    }

    private void handleGroupMessage(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            String appId,
            String bindingChatId) {

        // 校验独立系统群聊服务账号有效，避免未配置或失效触发外键异常
        Long groupBotUserId = properties.getChannel().getGroupBotUserId();
        if (groupBotUserId == null || groupBotUserId <= 0L) {
            logger.error("IM 群聊未配置系统群服务账号 webagent.channel.group-bot-user-id");
            safeReplyText(adapter, inbound, "群聊助手尚未完成服务账号配置，请联系管理员设置系统群服务账号。");
            return;
        }
        try {
            userAccountManager.findActiveUserById(groupBotUserId);
        } catch (BusinessException be) {
            logger.error("IM 群聊系统服务账号无效或已被禁用：groupBotUserId={}, error={}",
                    groupBotUserId, be.getMessage());
            safeReplyText(adapter, inbound, "群聊助手服务账号暂不可用，请联系管理员检查配置。");
            return;
        }

        String agentUserKey = "group:" + inbound.getChannelType().getCode() + ":" + bindingChatId;
        ActiveConversationState convState = loadAndHealActiveConversation(
                inbound.getChannelType(), appId, ChannelChatScopeEnum.GROUP, bindingChatId, groupBotUserId);
        ConversationDTO activeConv = convState.activeConv();
        PptDeckPO activeDeck = convState.activeDeck();

        ChannelCommandDecision decision = commandRouter.route(
                inbound.getTextContent(),
                activeConv,
                activeDeck != null ? activeDeck.getStage() : null,
                activeDeck != null ? activeDeck.getStatus() : null);

        // 解析群聊发送者绑定态并校验对应 Epsilon 账号活跃有效（杜绝已停用账号绕过 RBAC 使用群 /ppt 或 /web）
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

        boolean activeIsPpt = activeConv != null && AgentModeEnum.PPT.matches(activeConv.getMode());
        boolean activeIsWebApp = activeConv != null && AgentModeEnum.WEB_APP.matches(activeConv.getMode());
        boolean inOutlineDraft = activeDeck != null && PptDeckStatusEnum.OUTLINE_DRAFT.matches(activeDeck.getStatus());

        if (decision.action() == ChannelCommandActionEnum.NEW_CHAT) {
            if (activeIsPpt && inOutlineDraft && boundIdentity == null) {
                safeReplyText(adapter, inbound,
                        boundAccountDisabled
                                ? "你绑定的 Epsilon 账号当前已停用或不可用，暂无法操作群聊 PPT，请联系管理员。"
                                : "当前群正处于 PPT 大纲确认中，请先回复 /bind <绑定码> 绑定账号参与协作，或由已绑定成员发送 /new 切回普通对话。");
                return;
            }
            if (convState.binding() != null) {
                channelBindingManager.clearActiveConversation(convState.binding().getId());
            }
            safeReplyText(adapter, inbound, "已开启新对话，请直接发送你的问题，或发送 /ppt <主题>、/web <需求>。");
            return;
        }

        if (decision.action() == ChannelCommandActionEnum.PUBLISH_WEB_APP) {
            if (boundIdentity == null) {
                safeReplyText(adapter, inbound,
                        boundAccountDisabled
                                ? "你绑定的 Epsilon 账号当前已停用或不可用，暂无法发布群聊网页应用，请联系管理员。"
                                : "群聊使用 /web publish 发布网页应用需先绑定 Epsilon 账号：\n"
                                        + "请打开 " + resolvePublicBaseUrl() + " 个人中心 → 账号安全获取 8 位绑定码，然后在此回复 /bind <绑定码>。");
                return;
            }
            handlePublishWebApp(adapter, inbound, groupBotUserId, activeConv, decision.argument(), true);
            return;
        }

        ConversationDTO targetConv;
        String userPrompt;
        boolean heavyTask;

        if (decision.action() == ChannelCommandActionEnum.START_PPT) {
            if (boundIdentity == null) {
                safeReplyText(adapter, inbound,
                        boundAccountDisabled
                                ? "你绑定的 Epsilon 账号当前已停用或不可用，暂无法使用群聊 /ppt 功能，请联系管理员。"
                                : "群聊使用 /ppt 生成演示文稿需先绑定 Epsilon 账号：\n"
                                        + "请打开 " + resolvePublicBaseUrl() + " 个人中心 → 账号安全获取 8 位绑定码，然后在此回复 /bind <绑定码>。");
                return;
            }
            if (!StringUtils.hasText(decision.argument())) {
                safeReplyText(adapter, inbound, "请在 /ppt 后附上演示主题，例如：/ppt 2026 年度工作总结");
                return;
            }
            if (!checkAndIncrementGroupLimit(GroupLimitKind.PPT, inbound.getChannelType().getCode(), bindingChatId)) {
                safeReplyText(adapter, inbound, "本群本小时 PPT 生成次数已达上限，请稍后再试。");
                return;
            }
            targetConv = createAndBindConversation(
                    inbound.getChannelType(), appId, ChannelChatScopeEnum.GROUP, bindingChatId,
                    groupBotUserId, AgentModeEnum.PPT, decision.argument(), agentUserKey);
            userPrompt = decision.argument();
            heavyTask = true;
        } else if (decision.action() == ChannelCommandActionEnum.START_WEB_APP) {
            if (boundIdentity == null) {
                safeReplyText(adapter, inbound,
                        boundAccountDisabled
                                ? "你绑定的 Epsilon 账号当前已停用或不可用，暂无法使用群聊 /web 功能，请联系管理员。"
                                : "群聊使用 /web 构建网页应用需先绑定 Epsilon 账号：\n"
                                        + "请打开 " + resolvePublicBaseUrl() + " 个人中心 → 账号安全获取 8 位绑定码，然后在此回复 /bind <绑定码>。");
                return;
            }
            if (!StringUtils.hasText(decision.argument())) {
                safeReplyText(adapter, inbound, "请在 /web 后附上网页需求，例如：/web 做一个极简咖啡店官网（构建完成后可回复 /web publish 发布）");
                return;
            }
            if (!checkAndIncrementGroupLimit(GroupLimitKind.WEB, inbound.getChannelType().getCode(), bindingChatId)) {
                safeReplyText(adapter, inbound, "本群本小时网页应用构建次数已达上限，请稍后再试。");
                return;
            }
            targetConv = createAndBindConversation(
                    inbound.getChannelType(), appId, ChannelChatScopeEnum.GROUP, bindingChatId,
                    groupBotUserId, AgentModeEnum.WEB_APP, decision.argument(), agentUserKey);
            userPrompt = decision.argument();
            heavyTask = true;
        } else if (activeIsPpt) {
            // 【P1 强制按目标会话模式判权】
            if (boundIdentity == null) {
                if (inOutlineDraft || decision.action() == ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE) {
                    safeReplyText(adapter, inbound,
                            boundAccountDisabled
                                    ? "你绑定的 Epsilon 账号当前已停用或不可用，暂无法操作群聊 PPT，请联系管理员。"
                                    : "当前群正处于 PPT 大纲确认中，请先回复 /bind <绑定码> 绑定账号参与协作，或由已绑定成员发送 /new 切回普通对话。");
                    return;
                }
                // PPT 已 READY（非大纲确认期），未绑定用户发普通闲聊：绝不落入 PptModeHandler，切回新建群 CHAT 会话！
                if (!properties.getChannel().isAllowUnboundGroupChat()) {
                    safeReplyText(adapter, inbound,
                            "当前群聊需先绑定 Epsilon 账号才可对话，请登录 " + resolvePublicBaseUrl()
                                    + " 获取绑定码后回复 /bind <绑定码>。");
                    return;
                }
                if (!checkAndIncrementGroupLimit(GroupLimitKind.CHAT, inbound.getChannelType().getCode(), bindingChatId)) {
                    safeReplyText(adapter, inbound, "本群本小时对话次数已达上限，请稍后再试。");
                    return;
                }
                targetConv = createAndBindConversation(
                        inbound.getChannelType(), appId, ChannelChatScopeEnum.GROUP, bindingChatId,
                        groupBotUserId, AgentModeEnum.CHAT, decision.rawText(), agentUserKey);
                userPrompt = decision.rawText();
                heavyTask = false;
            } else {
                if (!checkAndIncrementGroupLimit(GroupLimitKind.PPT, inbound.getChannelType().getCode(), bindingChatId)) {
                    safeReplyText(adapter, inbound, "本群本小时 PPT 操作次数已达上限，请稍后再试。");
                    return;
                }
                targetConv = activeConv;
                userPrompt = decision.rawText();
                heavyTask = true;
            }
        } else if (activeIsWebApp) {
            // 【P1 强制按目标会话模式判权】未绑定成员绝不可穿透进入 WebAppModeHandler
            if (boundIdentity == null) {
                if (!properties.getChannel().isAllowUnboundGroupChat()) {
                    safeReplyText(adapter, inbound,
                            "当前群聊需先绑定 Epsilon 账号才可对话，请登录 " + resolvePublicBaseUrl()
                                    + " 获取绑定码后回复 /bind <绑定码>。");
                    return;
                }
                if (!checkAndIncrementGroupLimit(GroupLimitKind.CHAT, inbound.getChannelType().getCode(), bindingChatId)) {
                    safeReplyText(adapter, inbound, "本群本小时对话次数已达上限，请稍后再试。");
                    return;
                }
                targetConv = createAndBindConversation(
                        inbound.getChannelType(), appId, ChannelChatScopeEnum.GROUP, bindingChatId,
                        groupBotUserId, AgentModeEnum.CHAT, decision.rawText(), agentUserKey);
                userPrompt = decision.rawText();
                heavyTask = false;
            } else {
                if (!checkAndIncrementGroupLimit(GroupLimitKind.WEB, inbound.getChannelType().getCode(), bindingChatId)) {
                    safeReplyText(adapter, inbound, "本群本小时网页应用操作次数已达上限，请稍后再试。");
                    return;
                }
                targetConv = activeConv;
                userPrompt = decision.rawText();
                heavyTask = true;
            }
        } else {
            // 普通群聊 CHAT
            if (boundIdentity == null && !properties.getChannel().isAllowUnboundGroupChat()) {
                safeReplyText(adapter, inbound,
                        "当前群聊需先绑定 Epsilon 账号才可对话，请登录 " + resolvePublicBaseUrl()
                                + " 获取绑定码后回复 /bind <绑定码>。");
                return;
            }
            if (!checkAndIncrementGroupLimit(GroupLimitKind.CHAT, inbound.getChannelType().getCode(), bindingChatId)) {
                safeReplyText(adapter, inbound, "本群本小时对话次数已达上限，请稍后再试。");
                return;
            }
            if (activeConv == null) {
                targetConv = createAndBindConversation(
                        inbound.getChannelType(), appId, ChannelChatScopeEnum.GROUP, bindingChatId,
                        groupBotUserId, AgentModeEnum.CHAT, decision.rawText(), agentUserKey);
            } else {
                targetConv = activeConv;
            }
            userPrompt = decision.rawText();
            heavyTask = false;
        }

        // 解析 3 级降级 speakerLabel 并构造 promptPrefix（复用已查出的活跃用户信息避免重复查询）
        String boundNickname = activeBoundUser != null ? activeBoundUser.getNickname() : null;
        String speakerLabel = GroupSpeakerLabelUtils.resolve(
                boundNickname,
                inbound.getExternalNickname(),
                inbound.getChannelType().getCode(),
                inbound.getExternalGroupId(),
                inbound.getExternalUserId());
        String promptPrefix = GroupSpeakerLabelUtils.buildPromptPrefix(speakerLabel);

        submitAndAck(adapter, inbound, groupBotUserId, targetConv, userPrompt, promptPrefix, speakerLabel, heavyTask);
    }

    private void submitAndAck(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            Long ownerUserId,
            ConversationDTO targetConv,
            String userPrompt,
            String promptPrefix,
            String speakerLabel,
            boolean heavyTask) {

        InternalSubmitTurnParam turnParam = InternalSubmitTurnParam.builder()
                .userId(ownerUserId)
                .conversationId(targetConv.getId())
                .content(userPrompt)
                .promptPrefix(promptPrefix)
                .senderLabel(speakerLabel)
                .senderChannel(inbound.getChannelType().getCode())
                .enableThinking(Boolean.TRUE)
                .enableWebSearch(Boolean.FALSE)
                .completionCallback(result -> handleTurnCompletion(adapter, inbound, result))
                .build();

        try {
            turnService.submitInternalTurn(turnParam);
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.TURN_ACTIVE_CONFLICT) {
                safeReplyText(adapter, inbound, "当前任务仍在处理中，请稍候片刻。");
                return;
            }
            logger.warn("提交内部 IM 轮次失败：convId={}, code={}, msg={}",
                    targetConv.getId(), be.getErrorCode(), be.getMessage());
            safeReplyText(adapter, inbound, be.getMessage() != null ? be.getMessage() : "提交任务失败，请稍后重试。");
            return;
        }

        // 【P2 重任务即时占位 ACK（占 QQ msg_seq=1）】
        if (heavyTask) {
            String ackMsg = AgentModeEnum.WEB_APP.matches(targetConv.getMode())
                    ? "已收到，正在为你构建网页应用预览版，完成后第一时间发给你…"
                    : "已收到，正在为你处理 PPT，完成后第一时间发给你…";
            safeReplyText(adapter, inbound, ackMsg);
        }
    }

    /**
     * Step G: 轮次终态异步交付回调（按 DM / Group 精准输出文本、权威大纲、{@code .pptx} 与链接）。
     */
    void handleTurnCompletion(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            TurnCompletionResult result) {
        if (result == null) {
            return;
        }
        if (result.finalStatus() == TurnStatusEnum.ERROR) {
            safeReplyText(adapter, inbound, "处理请求时出现异常，请稍后重试。");
            return;
        }
        if (result.finalStatus() == TurnStatusEnum.STOPPED) {
            safeReplyText(adapter, inbound, "当前任务已停止。");
            return;
        }

        AgentModeEnum mode = result.mode() != null ? result.mode() : AgentModeEnum.CHAT;
        if (mode == AgentModeEnum.WEB_APP) {
            deliverWebAppResult(adapter, inbound, result);
        } else if (mode == AgentModeEnum.PPT) {
            deliverPptResult(adapter, inbound, result);
        } else {
            String text = StringUtils.hasText(result.assistantText()) ? result.assistantText() : "处理完成。";
            safeReplyText(adapter, inbound, text);
        }
    }

    private void handlePublishWebApp(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            Long ownerUserId,
            ConversationDTO activeConv,
            String rawVersionArg,
            boolean groupScope) {
        if (activeConv == null || !AgentModeEnum.WEB_APP.matches(activeConv.getMode())) {
            safeReplyText(adapter, inbound,
                    "当前对话不是网页应用会话，请先发送 /web <需求> 构建应用，构建完成后再发送 /web publish 发布。");
            return;
        }

        SiteDTO site = siteService.findByConversationId(activeConv.getId());
        if (site == null || site.getId() == null) {
            safeReplyText(adapter, inbound, "未找到当前会话关联的网页应用，请先发送 /web <需求> 进行构建。");
            return;
        }

        Integer targetVersion = null;
        if (StringUtils.hasText(rawVersionArg)) {
            targetVersion = parsePublishVersion(rawVersionArg);
            if (targetVersion == null) {
                safeReplyText(adapter, inbound, "版本号格式有误，请发送 /web publish（发布最新预览版）或 /web publish v1。");
                return;
            }
        }

        try {
            PublishResultVO published = publishService.publish(
                    new SiteVersionParam(ownerUserId, site.getId(), targetVersion));
            String fullPublishUrl = toAbsolutePublicUrl(published.getPublishUrl());
            Integer liveVersion = published.getCurrentVersion();
            if (groupScope) {
                safeReplyText(adapter, inbound,
                        "网页应用 v" + liveVersion + " 已正式发布！全群可直接免登访问：\n"
                                + "公开访问链接：" + fullPublishUrl);
            } else {
                String workbenchUrl = resolvePublicBaseUrl() + "/c/" + activeConv.getId();
                safeReplyText(adapter, inbound,
                        "网页应用 v" + liveVersion + " 已正式发布！\n"
                                + "公开访问链接：" + fullPublishUrl + "\n"
                                + "工作台管理与回滚：" + workbenchUrl);
            }
        } catch (BusinessException be) {
            safeReplyText(adapter, inbound, be.getMessage() != null ? be.getMessage() : "发布失败，请确认应用已完成构建。");
        }
    }

    private void deliverWebAppResult(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            TurnCompletionResult result) {
        String baseText = StringUtils.hasText(result.assistantText()) ? result.assistantText() : "网页应用预览版已构建完成。";
        if (result.builtSiteVersionInTurn() != null) {
            if (inbound.getChatScope() == ChannelChatScopeEnum.GROUP) {
                String reply = baseText
                        + "\n\n预览版本 v" + result.builtSiteVersionInTurn() + " 已就绪（尚未发布）。\n"
                        + "已绑定成员回复 /web publish 即可一键发布获取全群免登访问链接！";
                safeReplyText(adapter, inbound, reply);
                return;
            }
            String workbenchUrl = resolvePublicBaseUrl() + "/c/" + result.conversationId();
            String reply = baseText
                    + "\n\n预览版本 v" + result.builtSiteVersionInTurn() + " 已就绪（尚未发布）。\n"
                    + "直接回复 /web publish 即可一键发布获取免登公开链接；\n"
                    + "工作台预览与编辑：" + workbenchUrl;
            safeReplyText(adapter, inbound, reply);
            return;
        }
        safeReplyText(adapter, inbound, baseText);
    }

    private void deliverPptResult(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            TurnCompletionResult result) {
        String stage = result.pptStageInTurn() != null ? result.pptStageInTurn().trim() : "";
        if ("outline".equalsIgnoreCase(stage)) {
            PptDeckPO deck = pptDeckManager.findByConversationId(result.conversationId());
            if (deck != null && deck.getOutlineJson() != null) {
                safeReplyText(adapter, inbound, PptOutlineFormatter.formatForIm(deck));
                return;
            }
            String fallback = StringUtils.hasText(result.assistantText())
                    ? result.assistantText()
                    : "PPT 大纲已生成，请回复「确认」开始生成完整演示文稿。";
            safeReplyText(adapter, inbound, fallback);
            return;
        }

        if ("ready".equalsIgnoreCase(stage) && result.pptArtifactIdInTurn() != null) {
            deliverReadyPptFile(adapter, inbound, result.conversationId(), result.pptArtifactIdInTurn());
            return;
        }

        String text = StringUtils.hasText(result.assistantText()) ? result.assistantText() : "处理完成。";
        safeReplyText(adapter, inbound, text);
    }

    private void deliverReadyPptFile(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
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

        boolean adapterPrefersPublicUrl = adapter.prefersPublicFileUrl(signedUrl);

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
                adapter.sendFileReply(ChannelFileReplyParam.builder()
                        .reply(ChannelOutboundReplyDTO.fromInbound(inbound, ""))
                        .filename(displayFilename)
                        .fileBytes(fileBytes)
                        .publicSignedUrl(signedUrl)
                        .contentType(contentType)
                        .build());
            } catch (Exception e) {
                logger.warn("通过 IM 渠道直传 .pptx 失败（将降级附带签名下载直链），channel={}, artifactId={}, error={}",
                        inbound.getChannelType().getCode(), artifactId, e.getMessage());
            }
        }

        StringBuilder summary = new StringBuilder(256);
        summary.append("PPT 已生成完毕！\n下载链接：").append(signedUrl);
        if (inbound.getChatScope() != ChannelChatScopeEnum.GROUP && conversationId != null) {
            summary.append("\n工作台在线精修：").append(publicBaseUrl).append("/c/").append(conversationId);
        }
        safeReplyText(adapter, inbound, summary.toString());
    }

    private record ActiveConversationState(
            ChannelConversationBindingPO binding,
            ConversationDTO activeConv,
            PptDeckPO activeDeck) {
    }

    private ActiveConversationState loadAndHealActiveConversation(
            ChannelTypeEnum channelType,
            String appId,
            ChannelChatScopeEnum scope,
            String bindingChatId,
            Long ownerUserId) {
        ChannelConversationBindingPO binding = channelBindingManager.findChatBinding(ChannelChatBindingParam.builder()
                .channelType(channelType.getCode())
                .appId(appId)
                .chatScope(scope.getCode())
                .externalChatId(bindingChatId)
                .build());
        if (binding == null || binding.getActiveConversationId() == null) {
            return new ActiveConversationState(binding, null, null);
        }
        try {
            ConversationDTO conv = conversationService.findOwnedConversation(
                    ownerUserId, binding.getActiveConversationId());
            PptDeckPO deck = AgentModeEnum.PPT.matches(conv.getMode())
                    ? pptDeckManager.findByConversationId(conv.getId())
                    : null;
            return new ActiveConversationState(binding, conv, deck);
        } catch (BusinessException be) {
            if (be.getErrorCode() == ErrorCodeEnum.NOT_FOUND || be.getErrorCode() == ErrorCodeEnum.FORBIDDEN) {
                logger.info("检测到 IM 活跃会话悬挂指针（已在 Web 端删除或换主），自动清理自愈：bindingId={}, convId={}",
                        binding.getId(), binding.getActiveConversationId());
                channelBindingManager.clearActiveConversation(binding.getId());
                return new ActiveConversationState(binding, null, null);
            }
            throw be;
        }
    }

    private ConversationDTO createAndBindConversation(
            ChannelTypeEnum channelType,
            String appId,
            ChannelChatScopeEnum scope,
            String bindingChatId,
            Long ownerUserId,
            AgentModeEnum mode,
            String rawTopic,
            String agentUserKey) {
        ConversationDTO created = conversationService.createChannelConversation(
                CreateChannelConversationParam.builder()
                        .ownerUserId(ownerUserId)
                        .mode(mode)
                        .title(buildInitialTitle(rawTopic))
                        .sourceChannel(channelType)
                        .sourceScope(scope)
                        .agentUserKey(agentUserKey)
                        .build());
        channelBindingManager.upsertChatBinding(ChannelChatBindingParam.builder()
                .channelType(channelType.getCode())
                .appId(appId)
                .chatScope(scope.getCode())
                .externalChatId(bindingChatId)
                .ownerUserId(ownerUserId)
                .activeConversationId(created.getId())
                .build());
        return created;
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
                    + "• 直接 @我 提问：普通群聊对话（无需绑定）\n"
                    + "• /ppt <主题>：生成 PPT 大纲与 .pptx 文件（需先 /bind）\n"
                    + "• /web <需求>：构建网页应用预览版（需先 /bind）\n"
                    + "• /web publish [v版本号]：一键发布本群网页应用获取免登公开链接（需先 /bind）\n"
                    + "• /new：重置本群当前对话\n"
                    + "• /bind <8位绑定码>：绑定或切换 Epsilon 账号\n"
                    + "• /help：查看本帮助\n"
                    + "Web 工作台：" + baseUrl;
        }
        return "Epsilon 私聊助手可用指令：\n"
                + "• 直接发文字：智能对话（共享你的个人长期记忆）\n"
                + "• /ppt <主题>：生成 PPT 大纲，确认后直传 .pptx 与精修链接\n"
                + "• /web <需求>：异步构建网页预览版\n"
                + "• /web publish [v版本号]：一键发布当前网页应用并获取免登公开链接\n"
                + "• /new：开启新对话\n"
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
