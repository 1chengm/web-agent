package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.OAuthActionEnum;
import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.enums.UserStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.OAuthAvatarTransferHelper;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.mapper.UserMapper;
import com.mcc.webagent.mapper.UserOAuthIdentityMapper;
import com.mcc.webagent.model.po.UserOAuthIdentityPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.request.OAuthCallbackRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.OAuthAuthorizeVO;
import com.mcc.webagent.model.vo.OAuthCallbackVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.service.OAuthService;
import com.mcc.webagent.strategy.oauth.OAuthProviderExecutor;
import com.mcc.webagent.strategy.oauth.OAuthProviderStrategy;
import com.mcc.webagent.strategy.oauth.OAuthStatePayload;
import com.mcc.webagent.strategy.oauth.OAuthUserProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 第三方 OAuth 2.0 完整业务闭环服务实现。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Service
public class OAuthServiceImpl implements OAuthService {

    private static final Logger logger = LoggerFactory.getLogger(OAuthServiceImpl.class);

    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=com.mcc.webagent.config.PgJsonbTypeHandler";
    private static final Pattern SAFE_RELATIVE_REDIRECT_PATTERN = Pattern.compile("^/(?![/\\\\])[^\\r\\n]*$");
    private static final int MAX_REDIRECT_LENGTH = 256;
    private static final int STATE_BYTES = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /**
     * 原子读取并删除 Redis OAuth state 的 Lua 脚本（兼容 Redis 5/6/7）。
     */
    static final DefaultRedisScript<String> GET_AND_DELETE_STATE_SCRIPT = new DefaultRedisScript<>(
            "local val = redis.call('GET', KEYS[1]) "
                    + "if val then redis.call('DEL', KEYS[1]) end "
                    + "return val",
            String.class);

    private final OAuthProviderExecutor providerExecutor;
    private final UserAccountManager userAccountManager;
    private final UserMapper userMapper;
    private final UserOAuthIdentityMapper identityMapper;
    private final OAuthAvatarTransferHelper avatarTransferHelper;
    private final JwtUtils jwtUtils;
    private final WebAgentProperties properties;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final ObjectMapper objectMapper;

    public OAuthServiceImpl(
            OAuthProviderExecutor providerExecutor,
            UserAccountManager userAccountManager,
            UserMapper userMapper,
            UserOAuthIdentityMapper identityMapper,
            OAuthAvatarTransferHelper avatarTransferHelper,
            JwtUtils jwtUtils,
            WebAgentProperties properties,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            @Qualifier("jackson2ObjectMapper") ObjectMapper objectMapper) {
        this.providerExecutor = providerExecutor;
        this.userAccountManager = userAccountManager;
        this.userMapper = userMapper;
        this.identityMapper = identityMapper;
        this.avatarTransferHelper = avatarTransferHelper;
        this.jwtUtils = jwtUtils;
        this.properties = properties;
        this.redisTemplateProvider = redisTemplateProvider;
        this.objectMapper = objectMapper;
    }

    @Override
    public OAuthAuthorizeVO createLoginAuthorizeUrl(String provider, String rawRedirect) {
        OAuthProviderStrategy strategy = providerExecutor.resolveEnabled(provider);
        String safeRedirect = sanitizeRedirect(rawRedirect);
        String state = generateStateToken();

        OAuthStatePayload payload = new OAuthStatePayload(
                OAuthActionEnum.LOGIN, strategy.provider().getCode(), null, safeRedirect);
        saveStatePayload(state, payload);

        String authorizeUrl = strategy.buildAuthorizeUrl(state, strategy.redirectUri());
        return new OAuthAuthorizeVO(authorizeUrl, state);
    }

    @Override
    public OAuthAuthorizeVO createBindAuthorizeUrl(Long userId, String provider) {
        userAccountManager.requireActiveUser(userId);
        OAuthProviderStrategy strategy = providerExecutor.resolveEnabled(provider);

        UserOAuthIdentityPO existingForUser = findActiveByUserAndProvider(
                userId, strategy.provider().getCode(), strategy.appId());
        if (existingForUser != null) {
            throw BusinessException.of(
                    ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT, "当前账号已绑定该第三方平台，请先解绑");
        }

        String state = generateStateToken();
        OAuthStatePayload payload = new OAuthStatePayload(
                OAuthActionEnum.BIND, strategy.provider().getCode(), userId, "/");
        saveStatePayload(state, payload);

        String authorizeUrl = strategy.buildAuthorizeUrl(state, strategy.redirectUri());
        return new OAuthAuthorizeVO(authorizeUrl, state);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OAuthCallbackVO handleCallback(
            String provider,
            OAuthCallbackRequest request,
            Long currentUserId) {
        if (request == null || isBlank(request.getCode()) || isBlank(request.getState())) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_STATE_INVALID, "授权码或状态参数缺失");
        }
        OAuthProviderStrategy strategy = providerExecutor.resolveEnabled(provider);
        OAuthStatePayload statePayload = consumeStatePayload(request.getState().trim());

        if (statePayload == null
                || statePayload.getAction() == null
                || !strategy.provider().getCode().equalsIgnoreCase(statePayload.getProvider())) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_STATE_INVALID);
        }

        String safeRedirect = sanitizeRedirect(statePayload.getRedirect());
        if (statePayload.getAction() == OAuthActionEnum.BIND) {
            return handleBindCallback(strategy, request.getCode().trim(), statePayload, currentUserId, safeRedirect);
        }
        return handleLoginCallback(strategy, request.getCode().trim(), safeRedirect);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserVO unbind(Long userId, String provider) {
        UserPO user = userAccountManager.requireActiveUser(userId);
        OAuthProviderEnum providerEnum = providerExecutor.parseProvider(provider);

        List<UserOAuthIdentityPO> userIdentities = identityMapper.selectList(
                new LambdaQueryWrapper<UserOAuthIdentityPO>()
                        .eq(UserOAuthIdentityPO::getUserId, userId));
        if (userIdentities == null || userIdentities.isEmpty()) {
            throw BusinessException.notFound("未绑定该第三方账号");
        }
        UserOAuthIdentityPO target = userIdentities.stream()
                .filter(id -> providerEnum.getCode().equalsIgnoreCase(id.getProvider()))
                .findFirst()
                .orElseThrow(() -> BusinessException.notFound("未绑定该第三方账号"));

        // 防锁死校验：解绑后必须至少保留已验证邮箱、已验证手机或其余至少 1 个有效 OAuth 绑定
        boolean hasVerifiedEmail = !isBlank(user.getEmail()) && Boolean.TRUE.equals(user.getEmailVerified());
        boolean hasVerifiedPhone = !isBlank(user.getPhone()) && Boolean.TRUE.equals(user.getPhoneVerified());
        long remainingOAuthCount = userIdentities.stream()
                .filter(id -> !target.getId().equals(id.getId()))
                .count();
        if (!hasVerifiedEmail && !hasVerifiedPhone && remainingOAuthCount < 1L) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_UNBIND_LOCKOUT);
        }

        OffsetDateTime now = OffsetDateTime.now();
        identityMapper.update(null, new LambdaUpdateWrapper<UserOAuthIdentityPO>()
                .eq(UserOAuthIdentityPO::getId, target.getId())
                .eq(UserOAuthIdentityPO::getUserId, userId)
                .set(UserOAuthIdentityPO::getDeleteFlag, ChatConstant.DELETE_FLAG_DELETED)
                .set(UserOAuthIdentityPO::getUpdatedAt, now));

        return userAccountManager.buildUserVO(user);
    }

    private OAuthCallbackVO handleBindCallback(
            OAuthProviderStrategy strategy,
            String code,
            OAuthStatePayload statePayload,
            Long currentUserId,
            String safeRedirect) {
        // 严格会话一致性校验：必须是发起绑定时的同一登录用户
        if (currentUserId == null) {
            throw BusinessException.of(ErrorCodeEnum.UNAUTHORIZED, "请先登录后再完成第三方账号绑定");
        }
        if (!currentUserId.equals(statePayload.getUserId())) {
            throw BusinessException.of(ErrorCodeEnum.FORBIDDEN, "当前登录账号与发起绑定的账号不一致");
        }
        UserPO currentUser = userAccountManager.requireActiveUser(currentUserId);
        OAuthUserProfile profile = strategy.fetchUserProfile(code, strategy.redirectUri());
        OffsetDateTime now = OffsetDateTime.now();

        UserOAuthIdentityPO existingByUid = findActiveByProviderUid(
                profile.getProvider().getCode(), profile.getProviderAppId(), profile.getProviderUserId());
        if (existingByUid != null) {
            if (!currentUserId.equals(existingByUid.getUserId())) {
                throw BusinessException.of(ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT, "该第三方账号已绑定其他用户");
            }
            // 同一用户幂等重绑：刷新资料快照即可
            updateIdentitySnapshot(existingByUid.getId(), profile, now, false);
            return new OAuthCallbackVO(
                    OAuthActionEnum.BIND.name(),
                    safeRedirect,
                    null,
                    userAccountManager.buildUserVO(currentUser));
        }

        UserOAuthIdentityPO existingForUser = findActiveByUserAndProvider(
                currentUserId, profile.getProvider().getCode(), profile.getProviderAppId());
        if (existingForUser != null) {
            throw BusinessException.of(
                    ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT, "当前账号已绑定其他同平台第三方账号，请先解绑");
        }

        insertIdentity(currentUserId, profile, now, false);
        UserVO userVO = userAccountManager.buildUserVO(currentUser);
        return new OAuthCallbackVO(OAuthActionEnum.BIND.name(), safeRedirect, null, userVO);
    }

    private OAuthCallbackVO handleLoginCallback(
            OAuthProviderStrategy strategy,
            String code,
            String safeRedirect) {
        OAuthUserProfile profile = strategy.fetchUserProfile(code, strategy.redirectUri());
        OffsetDateTime now = OffsetDateTime.now();

        // L1：优先按 (provider, app_id, provider_user_id) 命中已有绑定
        UserOAuthIdentityPO existingIdentity = findActiveByProviderUid(
                profile.getProvider().getCode(), profile.getProviderAppId(), profile.getProviderUserId());
        if (existingIdentity != null) {
            UserPO user = userAccountManager.requireActiveUser(existingIdentity.getUserId());
            updateIdentitySnapshot(existingIdentity.getId(), profile, now, true);
            userAccountManager.touchLastLoginAt(user.getId(), now);
            user.setLastLoginAt(now);
            return buildLoginResult(user, safeRedirect);
        }

        // L3：未命中绑定时，检查是否带有第三方 primary + verified 邮箱
        if (profile.isEmailVerified() && !isBlank(profile.getEmail())) {
            String normalizedEmail = userAccountManager.normalizeAndValidateEmail(profile.getEmail());
            UserPO existingUser = userAccountManager.findByEmail(normalizedEmail);
            if (existingUser != null) {
                if (!Boolean.TRUE.equals(existingUser.getEmailVerified())) {
                    throw BusinessException.of(
                            ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT,
                            "该邮箱账号尚未验证，请先使用邮箱登录后在个人中心手动绑定");
                }
                if (!UserStatusEnum.NORMAL.matches(existingUser.getStatus())) {
                    throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
                }
                UserOAuthIdentityPO alreadyBound = findActiveByUserAndProvider(
                        existingUser.getId(), profile.getProvider().getCode(), profile.getProviderAppId());
                if (alreadyBound != null) {
                    throw BusinessException.of(
                            ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT,
                            "该邮箱账号已绑定其他 " + profile.getProvider().getCode() + " 账号");
                }
                // 双验证自动合并绑定
                insertIdentity(existingUser.getId(), profile, now, true);
                userAccountManager.touchLastLoginAt(existingUser.getId(), now);
                existingUser.setLastLoginAt(now);
                return buildLoginResult(existingUser, safeRedirect);
            }
            // L6：带已验证邮箱静默注册
            UserPO created = silentRegisterUser(profile, normalizedEmail, true, now);
            return buildLoginResult(created, safeRedirect);
        }

        // L7：无已验证邮箱静默注册
        UserPO created = silentRegisterUser(profile, null, false, now);
        return buildLoginResult(created, safeRedirect);
    }

    private UserPO silentRegisterUser(
            OAuthUserProfile profile,
            String verifiedEmail,
            boolean emailVerified,
            OffsetDateTime now) {
        String avatarUrl = avatarTransferHelper != null
                ? avatarTransferHelper.transferOrFallback(profile.getAvatarUrl())
                : profile.getAvatarUrl();
        if (avatarUrl != null && avatarUrl.length() > ChatConstant.MAX_AVATAR_URL_LENGTH) {
            avatarUrl = avatarUrl.substring(0, ChatConstant.MAX_AVATAR_URL_LENGTH);
        }

        UserPO user = new UserPO();
        user.setEmail(verifiedEmail);
        user.setEmailVerified(emailVerified);
        user.setPhone(null);
        user.setPhoneVerified(Boolean.FALSE);
        user.setPasswordHash(null);
        user.setNickname(userAccountManager.resolveOAuthNickname(profile));
        user.setAvatarUrl(avatarUrl);
        user.setStatus(UserStatusEnum.NORMAL.getCode());
        user.setDeleteFlag(ChatConstant.DELETE_FLAG_ACTIVE);
        user.setLastLoginAt(now);
        user.setCreatedAt(now);
        user.setUpdatedAt(now);

        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT, "账号创建冲突，请重试");
        }
        userAccountManager.assignDefaultUserRole(user.getId());
        insertIdentity(user.getId(), profile, now, true);
        return user;
    }

    private OAuthCallbackVO buildLoginResult(UserPO user, String safeRedirect) {
        String token = jwtUtils.generateToken(user.getId());
        UserVO userVO = userAccountManager.buildUserVO(user);
        AuthVO authVO = new AuthVO(token, userVO);
        return new OAuthCallbackVO(OAuthActionEnum.LOGIN.name(), safeRedirect, authVO, userVO);
    }

    private void insertIdentity(Long userId, OAuthUserProfile profile, OffsetDateTime now, boolean setLastLogin) {
        UserOAuthIdentityPO po = new UserOAuthIdentityPO();
        po.setUserId(userId);
        po.setProviderFamily(profile.getProviderFamily().getCode());
        po.setProvider(profile.getProvider().getCode());
        po.setProviderAppId(profile.getProviderAppId() != null ? profile.getProviderAppId() : "");
        po.setProviderUserId(profile.getProviderUserId());
        po.setUnionId(profile.getUnionId());
        po.setProviderUsername(truncate(profile.getUsername(), 128));
        po.setProviderNickname(truncate(profile.getNickname(), 128));
        po.setProviderAvatar(truncate(profile.getAvatarUrl(), 512));
        po.setProviderEmail(truncate(profile.getEmail(), 255));
        po.setRawProfile(profile.getRawProfile() != null ? profile.getRawProfile() : Collections.emptyMap());
        po.setDeleteFlag(ChatConstant.DELETE_FLAG_ACTIVE);
        po.setLastLoginAt(setLastLogin ? now : null);
        po.setCreatedAt(now);
        po.setUpdatedAt(now);
        try {
            identityMapper.insert(po);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT, "该第三方账号已被绑定");
        }
    }

    private void updateIdentitySnapshot(
            Long identityId,
            OAuthUserProfile profile,
            OffsetDateTime now,
            boolean updateLastLogin) {
        Map<String, Object> raw = profile.getRawProfile() != null ? profile.getRawProfile() : Collections.emptyMap();
        LambdaUpdateWrapper<UserOAuthIdentityPO> wrapper = new LambdaUpdateWrapper<UserOAuthIdentityPO>()
                .eq(UserOAuthIdentityPO::getId, identityId)
                .set(UserOAuthIdentityPO::getProviderUsername, truncate(profile.getUsername(), 128))
                .set(UserOAuthIdentityPO::getProviderNickname, truncate(profile.getNickname(), 128))
                .set(UserOAuthIdentityPO::getProviderAvatar, truncate(profile.getAvatarUrl(), 512))
                .set(UserOAuthIdentityPO::getProviderEmail, truncate(profile.getEmail(), 255))
                .set(UserOAuthIdentityPO::getRawProfile, raw, JSONB_TYPE_HANDLER_MAPPING)
                .set(UserOAuthIdentityPO::getUpdatedAt, now);
        if (updateLastLogin) {
            wrapper.set(UserOAuthIdentityPO::getLastLoginAt, now);
        }
        identityMapper.update(null, wrapper);
    }

    private UserOAuthIdentityPO findActiveByProviderUid(String provider, String appId, String providerUserId) {
        return identityMapper.selectOne(new LambdaQueryWrapper<UserOAuthIdentityPO>()
                .eq(UserOAuthIdentityPO::getProvider, provider)
                .eq(UserOAuthIdentityPO::getProviderAppId, appId != null ? appId : "")
                .eq(UserOAuthIdentityPO::getProviderUserId, providerUserId));
    }

    private UserOAuthIdentityPO findActiveByUserAndProvider(Long userId, String provider, String appId) {
        return identityMapper.selectOne(new LambdaQueryWrapper<UserOAuthIdentityPO>()
                .eq(UserOAuthIdentityPO::getUserId, userId)
                .eq(UserOAuthIdentityPO::getProvider, provider)
                .eq(UserOAuthIdentityPO::getProviderAppId, appId != null ? appId : ""));
    }

    private void saveStatePayload(String state, OAuthStatePayload payload) {
        StringRedisTemplate redis = requireRedis();
        int ttlSeconds = Math.max(60, properties.getOauth().getStateTtlSeconds());
        String key = RedisKeyConstant.buildOAuthStateKey(state);
        try {
            String json = objectMapper.writeValueAsString(payload);
            redis.opsForValue().set(key, json, Duration.ofSeconds(ttlSeconds));
        } catch (Exception e) {
            logger.error("序列化或保存 OAuth state 失败：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR, "生成授权状态失败");
        }
    }

    private OAuthStatePayload consumeStatePayload(String state) {
        StringRedisTemplate redis = requireRedis();
        String key = RedisKeyConstant.buildOAuthStateKey(state);
        String json = redis.execute(GET_AND_DELETE_STATE_SCRIPT, List.of(key));
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, OAuthStatePayload.class);
        } catch (Exception e) {
            logger.warn("反序列化 OAuth state 失败：{}", e.getMessage());
            return null;
        }
    }

    private StringRedisTemplate requireRedis() {
        StringRedisTemplate redis = redisTemplateProvider != null
                ? redisTemplateProvider.getIfAvailable()
                : null;
        if (redis == null) {
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "Redis 服务暂不可用");
        }
        return redis;
    }

    static String sanitizeRedirect(String rawRedirect) {
        if (rawRedirect == null || rawRedirect.isBlank()) {
            return "/";
        }
        String trimmed = rawRedirect.trim();
        if (trimmed.length() > MAX_REDIRECT_LENGTH
                || !SAFE_RELATIVE_REDIRECT_PATTERN.matcher(trimmed).matches()) {
            return "/";
        }
        return trimmed;
    }

    private static String generateStateToken() {
        byte[] bytes = new byte[STATE_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
