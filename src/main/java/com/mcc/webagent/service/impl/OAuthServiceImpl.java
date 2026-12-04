package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.common.enums.OAuthActionEnum;
import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.enums.UserStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.UserValidationUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.mapper.UserOAuthIdentityMapper;
import com.mcc.webagent.model.dto.OAuthStateDTO;
import com.mcc.webagent.model.dto.OAuthUserProfileDTO;
import com.mcc.webagent.model.dto.UserCreateDTO;
import com.mcc.webagent.model.dto.UserUpdateDTO;
import com.mcc.webagent.model.param.OAuthCallbackParam;
import com.mcc.webagent.model.param.UploadBytesParam;
import com.mcc.webagent.model.po.UserOAuthIdentityPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.FileUploadVO;
import com.mcc.webagent.model.vo.OAuthAuthorizeVO;
import com.mcc.webagent.model.vo.OAuthCallbackVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.rpc.http.ExternalAvatarHttpClient;
import com.mcc.webagent.service.FileStorageService;
import com.mcc.webagent.service.OAuthService;
import com.mcc.webagent.strategy.oauth.OAuthProviderExecutor;
import com.mcc.webagent.strategy.oauth.OAuthProviderStrategy;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 第三方 OAuth 2.0 业务编排服务实现：
 * 专注登录、双验证合并、静默注册、绑定会话校验与解绑防锁死编排；
 * 统一使用 DTO/Param 传递、标准 CRUD 方法命名与 {@link BeanCopyUtils} 属性拷贝。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Service
@RequiredArgsConstructor
public class OAuthServiceImpl implements OAuthService {

    private static final Logger logger = LoggerFactory.getLogger(OAuthServiceImpl.class);

    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=com.mcc.webagent.config.PgJsonbTypeHandler";
    private static final Pattern SAFE_RELATIVE_REDIRECT_PATTERN = Pattern.compile("^/(?![/\\\\])[^\\r\\n]*$");
    private static final int MAX_REDIRECT_LENGTH = 256;
    private static final int STATE_BYTES = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    static final DefaultRedisScript<String> GET_AND_DELETE_STATE_SCRIPT = new DefaultRedisScript<>(
            "local val = redis.call('GET', KEYS[1]) "
                    + "if val then redis.call('DEL', KEYS[1]) end "
                    + "return val",
            String.class);

    private final OAuthProviderExecutor providerExecutor;
    private final UserAccountManager userAccountManager;
    private final UserOAuthIdentityMapper identityMapper;
    private final ExternalAvatarHttpClient externalAvatarHttpClient;
    private final FileStorageService fileStorageService;
    private final JwtUtils jwtUtils;
    private final WebAgentProperties properties;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper objectMapper;

    @Override
    public OAuthAuthorizeVO createLoginAuthorizeUrl(String provider, String rawRedirect) {
        OAuthProviderStrategy strategy = providerExecutor.resolveEnabled(provider);
        String safeRedirect = sanitizeRedirect(rawRedirect);
        String state = generateStateToken();

        saveStateDTO(state, new OAuthStateDTO(
                OAuthActionEnum.LOGIN, strategy.provider().getCode(), null, safeRedirect));
        return new OAuthAuthorizeVO(strategy.buildAuthorizeUrl(state, strategy.redirectUri()), state);
    }

    @Override
    public OAuthAuthorizeVO createBindAuthorizeUrl(Long userId, String provider) {
        userAccountManager.findActiveUserById(userId);
        OAuthProviderStrategy strategy = providerExecutor.resolveEnabled(provider);

        UserOAuthIdentityPO existingForUser = findIdentityByUserAndProvider(
                userId, strategy.provider().getCode(), strategy.appId());
        if (existingForUser != null) {
            throw BusinessException.of(
                    ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT, "当前账号已绑定该第三方平台，请先解绑");
        }

        String state = generateStateToken();
        saveStateDTO(state, new OAuthStateDTO(
                OAuthActionEnum.BIND, strategy.provider().getCode(), userId, "/"));
        return new OAuthAuthorizeVO(strategy.buildAuthorizeUrl(state, strategy.redirectUri()), state);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OAuthCallbackVO handleCallback(OAuthCallbackParam param) {
        if (param == null || !StringUtils.hasText(param.getCode()) || !StringUtils.hasText(param.getState())) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_STATE_INVALID, "授权码或状态参数缺失");
        }
        OAuthProviderStrategy strategy = providerExecutor.resolveEnabled(param.getProvider());
        OAuthStateDTO stateDTO = consumeStateDTO(param.getState().trim());

        if (stateDTO == null
                || stateDTO.getAction() == null
                || !strategy.provider().getCode().equalsIgnoreCase(stateDTO.getProvider())) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_STATE_INVALID);
        }

        String safeRedirect = sanitizeRedirect(stateDTO.getRedirect());
        if (stateDTO.getAction() == OAuthActionEnum.BIND) {
            return handleBindCallback(strategy, param.getCode().trim(), stateDTO, param.getCurrentUserId(), safeRedirect);
        }
        return handleLoginCallback(strategy, param.getCode().trim(), safeRedirect);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserVO unbind(Long userId, String provider) {
        UserPO user = userAccountManager.findActiveUserById(userId);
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

        boolean hasVerifiedEmail = StringUtils.hasText(user.getEmail()) && Boolean.TRUE.equals(user.getEmailVerified());
        boolean hasVerifiedPhone = StringUtils.hasText(user.getPhone()) && Boolean.TRUE.equals(user.getPhoneVerified());
        long remainingOAuthCount = userIdentities.stream()
                .filter(id -> !target.getId().equals(id.getId()))
                .count();
        if (!hasVerifiedEmail && !hasVerifiedPhone && remainingOAuthCount < 1L) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_UNBIND_LOCKOUT);
        }

        deleteIdentity(target.getId(), userId);
        return userAccountManager.getUserVO(user);
    }

    private OAuthCallbackVO handleBindCallback(
            OAuthProviderStrategy strategy,
            String code,
            OAuthStateDTO stateDTO,
            Long currentUserId,
            String safeRedirect) {
        if (currentUserId == null) {
            throw BusinessException.of(ErrorCodeEnum.UNAUTHORIZED, "请先登录后再完成第三方账号绑定");
        }
        if (!currentUserId.equals(stateDTO.getUserId())) {
            throw BusinessException.of(ErrorCodeEnum.FORBIDDEN, "当前登录账号与发起绑定的账号不一致");
        }
        UserPO currentUser = userAccountManager.findActiveUserById(currentUserId);
        OAuthUserProfileDTO profile = strategy.fetchUserProfile(code, strategy.redirectUri());

        UserOAuthIdentityPO existingByUid = findIdentityByProviderUid(
                profile.getProvider(), profile.getProviderAppId(), profile.getProviderUserId());
        if (existingByUid != null) {
            if (!currentUserId.equals(existingByUid.getUserId())) {
                throw BusinessException.of(ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT, "该第三方账号已绑定其他用户");
            }
            updateIdentity(existingByUid.getId(), profile, false);
            return new OAuthCallbackVO(
                    OAuthActionEnum.BIND.name(),
                    safeRedirect,
                    null,
                    userAccountManager.getUserVO(currentUser));
        }

        UserOAuthIdentityPO existingForUser = findIdentityByUserAndProvider(
                currentUserId, profile.getProvider(), profile.getProviderAppId());
        if (existingForUser != null) {
            throw BusinessException.of(
                    ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT, "当前账号已绑定其他同平台第三方账号，请先解绑");
        }

        insertIdentity(currentUserId, profile, false);
        return new OAuthCallbackVO(
                OAuthActionEnum.BIND.name(), safeRedirect, null, userAccountManager.getUserVO(currentUser));
    }

    private OAuthCallbackVO handleLoginCallback(
            OAuthProviderStrategy strategy,
            String code,
            String safeRedirect) {
        OAuthUserProfileDTO profile = strategy.fetchUserProfile(code, strategy.redirectUri());

        UserOAuthIdentityPO existingIdentity = findIdentityByProviderUid(
                profile.getProvider(), profile.getProviderAppId(), profile.getProviderUserId());
        if (existingIdentity != null) {
            UserPO user = userAccountManager.findActiveUserById(existingIdentity.getUserId());
            updateIdentity(existingIdentity.getId(), profile, true);
            userAccountManager.updateUser(UserUpdateDTO.builder()
                    .id(user.getId())
                    .lastLoginAt(OffsetDateTime.now())
                    .build());
            return getLoginCallbackVO(user, safeRedirect);
        }

        if (profile.isEmailVerified() && StringUtils.hasText(profile.getProviderEmail())) {
            String normalizedEmail = UserValidationUtils.normalizeAndValidateEmail(profile.getProviderEmail());
            UserPO existingUser = userAccountManager.findUserByEmail(normalizedEmail);
            if (existingUser != null) {
                if (!Boolean.TRUE.equals(existingUser.getEmailVerified())) {
                    throw BusinessException.of(
                            ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT,
                            "该邮箱账号尚未验证，请先使用邮箱登录后在个人中心手动绑定");
                }
                if (!UserStatusEnum.NORMAL.matches(existingUser.getStatus())) {
                    throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
                }
                UserOAuthIdentityPO alreadyBound = findIdentityByUserAndProvider(
                        existingUser.getId(), profile.getProvider(), profile.getProviderAppId());
                if (alreadyBound != null) {
                    throw BusinessException.of(
                            ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT,
                            "该邮箱账号已绑定其他 " + profile.getProvider() + " 账号");
                }
                insertIdentity(existingUser.getId(), profile, true);
                userAccountManager.updateUser(UserUpdateDTO.builder()
                        .id(existingUser.getId())
                        .lastLoginAt(OffsetDateTime.now())
                        .build());
                return getLoginCallbackVO(existingUser, safeRedirect);
            }
            return getLoginCallbackVO(registerOAuthUser(profile, normalizedEmail, true), safeRedirect);
        }

        return getLoginCallbackVO(registerOAuthUser(profile, null, false), safeRedirect);
    }

    private UserPO registerOAuthUser(
            OAuthUserProfileDTO profile,
            String verifiedEmail,
            boolean emailVerified) {
        String avatarUrl = UserValidationUtils.truncate(
                transferAvatarOrFallback(profile.getProviderAvatar()), ChatConstant.MAX_AVATAR_URL_LENGTH);

        UserCreateDTO createDTO = UserCreateDTO.builder()
                .email(verifiedEmail)
                .emailVerified(emailVerified)
                .phoneVerified(Boolean.FALSE)
                .nickname(UserValidationUtils.resolveOAuthNickname(profile))
                .avatarUrl(avatarUrl)
                .build();
        UserPO user;
        try {
            user = userAccountManager.insertUser(createDTO);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT, "账号创建冲突，请重试");
        }
        insertIdentity(user.getId(), profile, true);
        return user;
    }

    private String transferAvatarOrFallback(String externalAvatarUrl) {
        if (!StringUtils.hasText(externalAvatarUrl)) {
            return null;
        }
        String fallback = externalAvatarUrl.trim();
        if (externalAvatarHttpClient == null || fileStorageService == null || !fileStorageService.isAvailable()) {
            return fallback;
        }
        Optional<ExternalAvatarHttpClient.RemoteImage> fetched = externalAvatarHttpClient.fetchImage(fallback);
        if (fetched.isEmpty()) {
            return fallback;
        }
        try {
            ExternalAvatarHttpClient.RemoteImage img = fetched.get();
            FileUploadVO uploaded = fileStorageService.uploadBytes(UploadBytesParam.builder()
                    .dirOrScene(FileSceneEnum.AVATAR.name())
                    .data(img.bytes())
                    .contentType(img.contentType())
                    .extension(img.extension())
                    .originalFilename("oauth-avatar." + img.extension())
                    .build());
            return uploaded != null && StringUtils.hasText(uploaded.getUrl()) ? uploaded.getUrl() : fallback;
        } catch (Exception e) {
            logger.warn("OAuth 头像写入 MinIO 失败，回退外链：url={}, reason={}", fallback, e.getMessage());
            return fallback;
        }
    }

    private OAuthCallbackVO getLoginCallbackVO(UserPO user, String safeRedirect) {
        String token = jwtUtils.generateToken(user.getId());
        UserVO userVO = userAccountManager.getUserVO(user);
        return new OAuthCallbackVO(OAuthActionEnum.LOGIN.name(), safeRedirect, new AuthVO(token, userVO), userVO);
    }

    private void insertIdentity(Long userId, OAuthUserProfileDTO profile, boolean setLastLogin) {
        OffsetDateTime now = OffsetDateTime.now();
        UserOAuthIdentityPO po = BeanCopyUtils.copy(profile, UserOAuthIdentityPO::new);
        po.setUserId(userId);
        if (po.getProviderAppId() == null) {
            po.setProviderAppId("");
        }
        if (po.getRawProfile() == null) {
            po.setRawProfile(Collections.emptyMap());
        }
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

    private void updateIdentity(Long identityId, OAuthUserProfileDTO profile, boolean updateLastLogin) {
        OffsetDateTime now = OffsetDateTime.now();
        Map<String, Object> raw = profile.getRawProfile() != null ? profile.getRawProfile() : Collections.emptyMap();
        LambdaUpdateWrapper<UserOAuthIdentityPO> wrapper = new LambdaUpdateWrapper<UserOAuthIdentityPO>()
                .eq(UserOAuthIdentityPO::getId, identityId)
                .set(UserOAuthIdentityPO::getProviderUsername, profile.getProviderUsername())
                .set(UserOAuthIdentityPO::getProviderNickname, profile.getProviderNickname())
                .set(UserOAuthIdentityPO::getProviderAvatar, profile.getProviderAvatar())
                .set(UserOAuthIdentityPO::getProviderEmail, profile.getProviderEmail())
                .set(UserOAuthIdentityPO::getRawProfile, raw, JSONB_TYPE_HANDLER_MAPPING)
                .set(UserOAuthIdentityPO::getUpdatedAt, now);
        if (StringUtils.hasText(profile.getUnionId())) {
            wrapper.set(UserOAuthIdentityPO::getUnionId, profile.getUnionId());
        }
        if (updateLastLogin) {
            wrapper.set(UserOAuthIdentityPO::getLastLoginAt, now);
        }
        identityMapper.update(null, wrapper);
    }

    private void deleteIdentity(Long identityId, Long userId) {
        identityMapper.update(null, new LambdaUpdateWrapper<UserOAuthIdentityPO>()
                .eq(UserOAuthIdentityPO::getId, identityId)
                .eq(UserOAuthIdentityPO::getUserId, userId)
                .set(UserOAuthIdentityPO::getDeleteFlag, ChatConstant.DELETE_FLAG_DELETED)
                .set(UserOAuthIdentityPO::getUpdatedAt, OffsetDateTime.now()));
    }

    private UserOAuthIdentityPO findIdentityByProviderUid(String provider, String appId, String providerUserId) {
        return identityMapper.selectOne(new LambdaQueryWrapper<UserOAuthIdentityPO>()
                .eq(UserOAuthIdentityPO::getProvider, provider)
                .eq(UserOAuthIdentityPO::getProviderAppId, appId != null ? appId : "")
                .eq(UserOAuthIdentityPO::getProviderUserId, providerUserId));
    }

    private UserOAuthIdentityPO findIdentityByUserAndProvider(Long userId, String provider, String appId) {
        return identityMapper.selectOne(new LambdaQueryWrapper<UserOAuthIdentityPO>()
                .eq(UserOAuthIdentityPO::getUserId, userId)
                .eq(UserOAuthIdentityPO::getProvider, provider)
                .eq(UserOAuthIdentityPO::getProviderAppId, appId != null ? appId : ""));
    }

    private void saveStateDTO(String state, OAuthStateDTO payload) {
        StringRedisTemplate redis = getRequiredRedis();
        int ttlSeconds = Math.max(60, properties.getOauth().getStateTtlSeconds());
        String key = RedisKeyConstant.buildOAuthStateKey(state);
        try {
            redis.opsForValue().set(key, objectMapper.writeValueAsString(payload), Duration.ofSeconds(ttlSeconds));
        } catch (Exception e) {
            logger.error("序列化或保存 OAuth state 失败：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR, "生成授权状态失败");
        }
    }

    private OAuthStateDTO consumeStateDTO(String state) {
        StringRedisTemplate redis = getRequiredRedis();
        String json = redis.execute(GET_AND_DELETE_STATE_SCRIPT, List.of(RedisKeyConstant.buildOAuthStateKey(state)));
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, OAuthStateDTO.class);
        } catch (Exception e) {
            logger.warn("反序列化 OAuth state 失败：{}", e.getMessage());
            return null;
        }
    }

    private StringRedisTemplate getRequiredRedis() {
        StringRedisTemplate redis = redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
        if (redis == null) {
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "Redis 服务暂不可用");
        }
        return redis;
    }

    static String sanitizeRedirect(String rawRedirect) {
        if (!StringUtils.hasText(rawRedirect)) {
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
}
