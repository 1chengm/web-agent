package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelBindingManager;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.param.ChannelBindByCodeParam;
import com.mcc.webagent.model.param.ChannelBindUpsertParam;
import com.mcc.webagent.model.param.ChannelChatBindingParam;
import com.mcc.webagent.model.param.ChannelIdentityQueryParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.vo.ChannelBindCodeVO;
import com.mcc.webagent.model.vo.ChannelBindingVO;
import com.mcc.webagent.service.ChannelBindService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 全渠道统一反向 {@code /bind} 绑定码服务默认实现：
 * <ul>
 *   <li>生成 8 位去易混字符随机码（{@value #BIND_CODE_ALPHABET}）并基于 {@code SETNX + TTL} 落 Redis；</li>
 *   <li>消费前优先检查按 {@code (channel, externalUserId)} 维度的试错冷却频控，防群聊内暴力猜测；</li>
 *   <li>通过 Lua {@code GET + DEL} 脚本原子消费绑定码，成功后立即清零试错计数；</li>
 *   <li>换绑时自动清理外部身份侧与目标用户侧双边旧绑定及旧 DM 会话指针，彻底杜绝串会话；</li>
 *   <li>解绑仅移除 IM 渠道映射与 DM 指针，绝不触发 {@link ErrorCodeEnum#OAUTH_UNBIND_LOCKOUT}。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Service
@RequiredArgsConstructor
public class ChannelBindServiceImpl implements ChannelBindService {

    private static final Logger logger = LoggerFactory.getLogger(ChannelBindServiceImpl.class);

    static final String BIND_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    static final int BIND_CODE_LENGTH = 8;
    private static final int MAX_CODE_GENERATE_RETRIES = 5;
    private static final int MIN_BIND_CODE_TTL_SECONDS = 60;
    private static final int MIN_FAIL_COOLDOWN_SECONDS = 60;
    private static final String BIND_COMMAND_PREFIX = "/bind ";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    static final DefaultRedisScript<String> GET_AND_DELETE_BIND_CODE_SCRIPT = new DefaultRedisScript<>(
            "local val = redis.call('GET', KEYS[1]) "
                    + "if val then redis.call('DEL', KEYS[1]) end "
                    + "return val",
            String.class);

    private final ChannelBindingManager channelBindingManager;
    private final ChannelTaskManager channelTaskManager;
    private final UserAccountManager userAccountManager;
    private final WebAgentProperties properties;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    @Override
    public ChannelBindCodeVO generateBindCode(Long currentUserId) {
        userAccountManager.findActiveUserById(currentUserId);
        StringRedisTemplate redis = getRequiredRedis();
        int ttlSeconds = Math.max(MIN_BIND_CODE_TTL_SECONDS, properties.getChannel().getBindCodeTtlSeconds());
        String userIdStr = String.valueOf(currentUserId);

        for (int attempt = 0; attempt < MAX_CODE_GENERATE_RETRIES; attempt++) {
            String code = generateRandomCode();
            String key = RedisKeyConstant.buildChannelBindCodeKey(code);
            Boolean saved = redis.opsForValue().setIfAbsent(key, userIdStr, Duration.ofSeconds(ttlSeconds));
            if (Boolean.TRUE.equals(saved)) {
                return new ChannelBindCodeVO(code, ttlSeconds, BIND_COMMAND_PREFIX + code);
            }
        }
        logger.error("连续 {} 次生成 IM 渠道绑定码均发生碰撞，userId={}", MAX_CODE_GENERATE_RETRIES, currentUserId);
        throw BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR, "生成绑定码失败，请稍后重试");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ChannelBindConsumeResultDTO bindByCode(ChannelBindByCodeParam param) {
        if (param == null
                || !StringUtils.hasText(param.getChannelType())
                || !StringUtils.hasText(param.getIdentityScope())
                || !StringUtils.hasText(param.getExternalUserId())) {
            throw BusinessException.badRequest("渠道绑定参数不完整");
        }
        ChannelTypeEnum channelEnum = ChannelTypeEnum.fromCode(param.getChannelType())
                .filter(ChannelTypeEnum::isImChannel)
                .orElseThrow(() -> BusinessException.of(ErrorCodeEnum.CHANNEL_UNSUPPORTED));
        ChannelIdentityScopeEnum scopeEnum = ChannelIdentityScopeEnum.fromCode(param.getIdentityScope())
                .orElseThrow(() -> BusinessException.badRequest("不支持的身份作用域：" + param.getIdentityScope()));

        String channelCode = channelEnum.getCode();
        String appId = normalizeKeyPart(param.getAppId());
        String scopeCode = scopeEnum.getCode();
        String extGroupId = normalizeKeyPart(param.getExternalGroupId());
        String extUserId = param.getExternalUserId().trim();

        StringRedisTemplate redis = getRequiredRedis();
        String failKey = RedisKeyConstant.buildChannelBindFailKey(channelCode, extUserId);
        int maxFailAttempts = Math.max(1, properties.getChannel().getBindMaxFailAttempts());
        int failCooldownSeconds = Math.max(
                MIN_FAIL_COOLDOWN_SECONDS, properties.getChannel().getBindFailCooldownSeconds());

        ensureWithinFailLimit(redis, failKey, maxFailAttempts);

        String normalizedCode = param.getCode() != null
                ? param.getCode().trim().toUpperCase(Locale.ROOT)
                : "";
        if (!isValidBindCodeFormat(normalizedCode)) {
            incrementFailCounter(redis, failKey, failCooldownSeconds);
            throw BusinessException.of(ErrorCodeEnum.CHANNEL_BIND_CODE_INVALID);
        }

        String rawUserId = redis.execute(
                GET_AND_DELETE_BIND_CODE_SCRIPT,
                List.of(RedisKeyConstant.buildChannelBindCodeKey(normalizedCode)));
        Long targetUserId = parsePositiveUserId(rawUserId);
        if (targetUserId == null) {
            incrementFailCounter(redis, failKey, failCooldownSeconds);
            throw BusinessException.of(ErrorCodeEnum.CHANNEL_BIND_CODE_INVALID);
        }

        redis.delete(failKey);

        UserPO targetUser = userAccountManager.findActiveUserById(targetUserId);

        ChannelIdentityQueryParam queryParam = ChannelIdentityQueryParam.builder()
                .channelType(channelCode)
                .appId(appId)
                .identityScope(scopeCode)
                .externalGroupId(extGroupId)
                .externalUserId(extUserId)
                .build();
        ChannelBindUpsertParam upsertParam = ChannelBindUpsertParam.builder()
                .userId(targetUserId)
                .channelType(channelCode)
                .appId(appId)
                .identityScope(scopeCode)
                .externalGroupId(extGroupId)
                .externalUserId(extUserId)
                .unionId(trimToNull(param.getUnionId()))
                .externalNickname(trimToNull(param.getExternalNickname()))
                .build();

        ChannelUserIdentityPO prevByExt = channelBindingManager.findActiveIdentity(queryParam);
        if (prevByExt != null && Objects.equals(prevByExt.getUserId(), targetUserId)) {
            channelBindingManager.updateIdentityMetadata(prevByExt.getId(), upsertParam);
            return new ChannelBindConsumeResultDTO(targetUserId, targetUser.getNickname(), false);
        }

        boolean switchedFromPrevious = false;
        if (prevByExt != null) {
            channelBindingManager.deleteIdentity(prevByExt.getId());
            clearDmWindowState(channelCode, appId, extUserId);
            switchedFromPrevious = true;
        }

        ChannelUserIdentityPO prevByUser =
                channelBindingManager.findActiveIdentityByUserAndScope(targetUserId, queryParam);
        if (prevByUser != null) {
            channelBindingManager.deleteIdentity(prevByUser.getId());
            if (StringUtils.hasText(prevByUser.getExternalUserId())) {
                clearDmWindowState(channelCode, appId, prevByUser.getExternalUserId());
            }
        }

        try {
            channelBindingManager.insertIdentity(upsertParam);
        } catch (DuplicateKeyException e) {
            throw BusinessException.conflict(ErrorCodeEnum.RESOURCE_CONFLICT, "IM 账号绑定冲突，请重试");
        }
        return new ChannelBindConsumeResultDTO(targetUserId, targetUser.getNickname(), switchedFromPrevious);
    }

    @Override
    public List<ChannelBindingVO> listUserBindings(Long currentUserId) {
        userAccountManager.findActiveUserById(currentUserId);
        List<ChannelUserIdentityPO> identities = channelBindingManager.listActiveIdentitiesByUserId(currentUserId);
        return BeanCopyUtils.copyList(identities, ChannelBindingVO::new);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void unbindChannel(Long currentUserId, Long bindingId) {
        if (bindingId == null || bindingId <= 0L) {
            throw BusinessException.badRequest("绑定记录 ID 非法");
        }
        userAccountManager.findActiveUserById(currentUserId);
        ChannelUserIdentityPO target = channelBindingManager.findActiveIdentityById(bindingId, currentUserId);
        if (target == null) {
            throw BusinessException.notFound("未找到对应的 IM 渠道绑定记录");
        }

        channelBindingManager.deleteIdentity(target.getId());
        if (StringUtils.hasText(target.getExternalUserId())) {
            clearDmWindowState(target.getChannelType(), target.getAppId(), target.getExternalUserId());
        }
    }

    private void clearDmWindowState(String channelType, String appId, String externalUserId) {
        channelBindingManager.deleteDmChatBinding(
                ChannelChatBindingParam.forDm(channelType, appId, externalUserId));
        channelTaskManager.archiveWindowTasks(ChannelTaskWindowParam.of(
                channelType, appId, ChannelChatScopeEnum.DM.getCode(), externalUserId));
    }

    private StringRedisTemplate getRequiredRedis() {
        StringRedisTemplate redis = redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
        if (redis == null) {
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "Redis 服务暂不可用");
        }
        return redis;
    }

    private static void ensureWithinFailLimit(StringRedisTemplate redis, String failKey, int maxFailAttempts) {
        ValueOperations<String, String> ops = redis.opsForValue();
        if (ops == null) {
            return;
        }
        String rawCount = ops.get(failKey);
        if (!StringUtils.hasText(rawCount)) {
            return;
        }
        try {
            int failCount = Integer.parseInt(rawCount.trim());
            if (failCount >= maxFailAttempts) {
                throw BusinessException.of(ErrorCodeEnum.TOO_MANY_REQUESTS, "绑定码尝试次数过多，请稍后再试");
            }
        } catch (NumberFormatException ignored) {
            // 非数字脏值不阻断正常流程
        }
    }

    private static void incrementFailCounter(StringRedisTemplate redis, String failKey, int cooldownSeconds) {
        ValueOperations<String, String> ops = redis.opsForValue();
        if (ops == null) {
            return;
        }
        ops.increment(failKey);
        redis.expire(failKey, Duration.ofSeconds(cooldownSeconds));
    }

    private static String generateRandomCode() {
        StringBuilder sb = new StringBuilder(BIND_CODE_LENGTH);
        int alphabetLen = BIND_CODE_ALPHABET.length();
        for (int i = 0; i < BIND_CODE_LENGTH; i++) {
            sb.append(BIND_CODE_ALPHABET.charAt(SECURE_RANDOM.nextInt(alphabetLen)));
        }
        return sb.toString();
    }

    static boolean isValidBindCodeFormat(String normalizedCode) {
        if (normalizedCode == null || normalizedCode.length() != BIND_CODE_LENGTH) {
            return false;
        }
        for (int i = 0; i < normalizedCode.length(); i++) {
            if (BIND_CODE_ALPHABET.indexOf(normalizedCode.charAt(i)) < 0) {
                return false;
            }
        }
        return true;
    }

    private static Long parsePositiveUserId(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            long id = Long.parseLong(raw.trim());
            return id > 0L ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String normalizeKeyPart(String raw) {
        return raw != null ? raw.trim() : "";
    }

    private static String trimToNull(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        return raw.trim();
    }
}
