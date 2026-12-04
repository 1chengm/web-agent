package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.OAuthActionEnum;
import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.enums.OAuthProviderFamilyEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.OAuthAvatarTransferHelper;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.mapper.RoleMapper;
import com.mcc.webagent.mapper.UserMapper;
import com.mcc.webagent.mapper.UserOAuthIdentityMapper;
import com.mcc.webagent.mapper.UserRoleMapper;
import com.mcc.webagent.model.po.RolePO;
import com.mcc.webagent.model.po.UserOAuthIdentityPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.po.UserRolePO;
import com.mcc.webagent.model.request.OAuthCallbackRequest;
import com.mcc.webagent.model.vo.OAuthAuthorizeVO;
import com.mcc.webagent.model.vo.OAuthCallbackVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.strategy.oauth.OAuthProviderExecutor;
import com.mcc.webagent.strategy.oauth.OAuthProviderStrategy;
import com.mcc.webagent.strategy.oauth.OAuthStatePayload;
import com.mcc.webagent.strategy.oauth.OAuthUserProfile;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link OAuthServiceImpl} 登录、自动合并、冲突拦截、静默注册、绑定会话校验与解绑防锁死全分支单元测试。
 *
 * @author web-agent
 * @since 2026-12-04
 */
class OAuthServiceImplTest {

    private OAuthProviderStrategy githubStrategy;
    private UserMapper userMapper;
    private RoleMapper roleMapper;
    private UserRoleMapper userRoleMapper;
    private UserOAuthIdentityMapper identityMapper;
    private OAuthAvatarTransferHelper avatarHelper;
    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private ObjectMapper objectMapper;
    private JwtUtils jwtUtils;
    private OAuthServiceImpl service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        MybatisConfiguration config = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), UserPO.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), RolePO.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), UserRolePO.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), UserOAuthIdentityPO.class);

        githubStrategy = mock(OAuthProviderStrategy.class);
        when(githubStrategy.provider()).thenReturn(OAuthProviderEnum.GITHUB);
        when(githubStrategy.family()).thenReturn(OAuthProviderFamilyEnum.GITHUB);
        when(githubStrategy.isEnabled()).thenReturn(true);
        when(githubStrategy.appId()).thenReturn("gh_app_1");
        when(githubStrategy.redirectUri()).thenReturn("https://www.epsilon.beauty/oauth/github/callback");
        when(githubStrategy.buildAuthorizeUrl(anyString(), anyString()))
                .thenAnswer(inv -> "https://github.com/login/oauth/authorize?state=" + inv.getArgument(0));

        userMapper = mock(UserMapper.class);
        roleMapper = mock(RoleMapper.class);
        userRoleMapper = mock(UserRoleMapper.class);
        identityMapper = mock(UserOAuthIdentityMapper.class);
        avatarHelper = mock(OAuthAvatarTransferHelper.class);
        when(avatarHelper.transferOrFallback(anyString())).thenAnswer(inv -> "https://minio/avatars/mirrored.png");

        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        ObjectProvider<StringRedisTemplate> redisProvider = mock(ObjectProvider.class);
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);

        WebAgentProperties props = new WebAgentProperties();
        props.getJwt().setSecret("oauth-unit-test-secret-key-at-least-32-bytes-long");
        props.getJwt().setTtlSeconds(3600L);
        jwtUtils = new JwtUtils(props);
        jwtUtils.init();

        objectMapper = new ObjectMapper();
        UserAccountManager accountManager = new UserAccountManager(userMapper, roleMapper, userRoleMapper, identityMapper);
        OAuthProviderExecutor executor = new OAuthProviderExecutor(List.of(githubStrategy));

        service = new OAuthServiceImpl(
                executor, accountManager, userMapper, identityMapper,
                avatarHelper, jwtUtils, props, redisProvider, objectMapper);
    }

    @Test
    void createLoginAuthorizeUrlSanitizesRedirectAndSavesStateInRedis() {
        OAuthAuthorizeVO vo1 = service.createLoginAuthorizeUrl("github", "/chat/42");
        assertThat(vo1.getAuthorizeUrl()).contains(vo1.getState());

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq("oauth:state:" + vo1.getState()), jsonCaptor.capture(), eq(Duration.ofSeconds(600)));
        assertThat(jsonCaptor.getValue()).contains("\"redirect\":\"/chat/42\"");

        assertThat(OAuthServiceImpl.sanitizeRedirect("//evil.com")).isEqualTo("/");
        assertThat(OAuthServiceImpl.sanitizeRedirect("https://evil.com/phish")).isEqualTo("/");
        assertThat(OAuthServiceImpl.sanitizeRedirect("/\\evil")).isEqualTo("/");
        assertThat(OAuthServiceImpl.sanitizeRedirect("/workspace?tab=1")).isEqualTo("/workspace?tab=1");
    }

    @SuppressWarnings("unchecked")
    @Test
    void loginHitExistingIdentityUpdatesSnapshotAndIssuesJwt() throws Exception {
        mockStatePayload(new OAuthStatePayload(OAuthActionEnum.LOGIN, "GITHUB", null, "/chat"));
        OAuthUserProfile profile = sampleProfile("1001", "octocat", "The Octocat", "alice@example.com", true);
        when(githubStrategy.fetchUserProfile("gh_code", githubStrategy.redirectUri())).thenReturn(profile);

        UserOAuthIdentityPO existingId = new UserOAuthIdentityPO();
        existingId.setId(55L);
        existingId.setUserId(10L);
        existingId.setProvider("GITHUB");
        when(identityMapper.selectOne(any())).thenReturn(existingId);

        UserPO user = activeUser(10L, "alice@example.com", true, "hashed");
        when(userMapper.selectById(10L)).thenReturn(user);
        when(userRoleMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(identityMapper.selectList(any())).thenReturn(List.of(existingId));

        OAuthCallbackRequest req = callbackReq("gh_code", "st1");
        OAuthCallbackVO vo = service.handleCallback("github", req, null);

        assertThat(vo.getAction()).isEqualTo("LOGIN");
        assertThat(vo.getRedirect()).isEqualTo("/chat");
        assertThat(vo.getAuth()).isNotNull();
        assertThat(jwtUtils.parseUserId(vo.getAuth().getToken())).contains(10L);
        verify(identityMapper).update(eq(null), any());
        verify(userMapper).update(eq(null), any());
    }

    @SuppressWarnings("unchecked")
    @Test
    void loginAutoMergesWhenVerifiedEmailAccountExistsAndHasNoOtherGitHub() throws Exception {
        mockStatePayload(new OAuthStatePayload(OAuthActionEnum.LOGIN, "GITHUB", null, "/"));
        OAuthUserProfile profile = sampleProfile("1002", "octo2", "Octo 2", "merge@example.com", true);
        when(githubStrategy.fetchUserProfile("code", githubStrategy.redirectUri())).thenReturn(profile);

        UserPO existingUser = activeUser(20L, "merge@example.com", true, "pbkdf2_hash");
        when(identityMapper.selectOne(any())).thenReturn(null, (UserOAuthIdentityPO) null);
        when(userMapper.selectOne(any())).thenReturn(existingUser);
        when(userRoleMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(identityMapper.selectList(any())).thenReturn(Collections.emptyList());

        OAuthCallbackVO vo = service.handleCallback("github", callbackReq("code", "st2"), null);

        assertThat(vo.getAction()).isEqualTo("LOGIN");
        assertThat(vo.getAuth()).isNotNull();
        assertThat(jwtUtils.parseUserId(vo.getAuth().getToken())).contains(20L);
        verify(identityMapper).insert(any(UserOAuthIdentityPO.class));
        verify(userMapper, never()).insert(any(UserPO.class));
    }

    @SuppressWarnings("unchecked")
    @Test
    void loginReturns409WhenExistingEmailUserIsUnverifiedOrAlreadyBoundToOtherGitHub() throws Exception {
        // 情况 1：已存在同邮箱账号但 email_verified=false -> 409
        mockStatePayload(new OAuthStatePayload(OAuthActionEnum.LOGIN, "GITHUB", null, "/"));
        OAuthUserProfile profile = sampleProfile("1003", "octo3", "Octo 3", "unverified@example.com", true);
        when(githubStrategy.fetchUserProfile("code", githubStrategy.redirectUri())).thenReturn(profile);
        when(identityMapper.selectOne(any())).thenReturn(null);
        when(userMapper.selectOne(any())).thenReturn(activeUser(21L, "unverified@example.com", false, "hash"));

        assertThatThrownBy(() -> service.handleCallback("github", callbackReq("code", "st3"), null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT);

        // 情况 2：已验证邮箱账号但已绑定其他 GitHub 账号 -> 409
        mockStatePayload(new OAuthStatePayload(OAuthActionEnum.LOGIN, "GITHUB", null, "/"));
        UserOAuthIdentityPO otherGh = new UserOAuthIdentityPO();
        otherGh.setId(99L);
        otherGh.setUserId(22L);
        when(identityMapper.selectOne(any())).thenReturn(null, otherGh);
        when(userMapper.selectOne(any())).thenReturn(activeUser(22L, "verified@example.com", true, "hash"));

        assertThatThrownBy(() -> service.handleCallback("github", callbackReq("code", "st4"), null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT);
    }

    @SuppressWarnings("unchecked")
    @Test
    void loginSilentRegistersWithOrWithoutEmailAssignsUserRoleAndMirrorsAvatar() throws Exception {
        mockStatePayload(new OAuthStatePayload(OAuthActionEnum.LOGIN, "GITHUB", null, "/"));
        OAuthUserProfile noEmailProfile = sampleProfile("7777", null, null, null, false);
        when(githubStrategy.fetchUserProfile("code_no_email", githubStrategy.redirectUri())).thenReturn(noEmailProfile);
        when(identityMapper.selectOne(any())).thenReturn(null);

        RolePO role = new RolePO();
        role.setId(1L);
        role.setCode("USER");
        role.setStatus((short) 1);
        when(roleMapper.selectOne(any())).thenReturn(role);
        when(userRoleMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(identityMapper.selectList(any())).thenReturn(Collections.emptyList());

        doAnswer(inv -> {
            UserPO u = inv.getArgument(0);
            u.setId(88L);
            return 1;
        }).when(userMapper).insert(any(UserPO.class));

        OAuthCallbackVO vo = service.handleCallback("github", callbackReq("code_no_email", "st5"), null);

        assertThat(vo.getAction()).isEqualTo("LOGIN");
        assertThat(vo.getAuth()).isNotNull();
        assertThat(jwtUtils.parseUserId(vo.getAuth().getToken())).contains(88L);
        assertThat(vo.getUser().getEmail()).isNull();
        assertThat(vo.getUser().getEmailVerified()).isFalse();
        assertThat(vo.getUser().getNickname()).isEqualTo("GitHub_7777");
        assertThat(vo.getUser().getAvatarUrl()).isEqualTo("https://minio/avatars/mirrored.png");
        verify(userRoleMapper).insert(any(UserRolePO.class));
        verify(identityMapper).insert(any(UserOAuthIdentityPO.class));
    }

    @SuppressWarnings("unchecked")
    @Test
    void bindEnforcesSessionMatchChecksConflictAndReturnsNullAuth() throws Exception {
        // 未登录 -> 401
        mockStatePayload(new OAuthStatePayload(OAuthActionEnum.BIND, "GITHUB", 10L, "/"));
        assertThatThrownBy(() -> service.handleCallback("github", callbackReq("c", "s"), null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.UNAUTHORIZED);

        // 登录人与 state.userId 不一致 -> 403
        mockStatePayload(new OAuthStatePayload(OAuthActionEnum.BIND, "GITHUB", 10L, "/"));
        assertThatThrownBy(() -> service.handleCallback("github", callbackReq("c", "s"), 99L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);

        // 目标 GitHub 已被他人绑定 -> 409
        mockStatePayload(new OAuthStatePayload(OAuthActionEnum.BIND, "GITHUB", 10L, "/"));
        when(userMapper.selectById(10L)).thenReturn(activeUser(10L, "me@example.com", true, "hash"));
        OAuthUserProfile profile = sampleProfile("555", "taken_gh", "Taken", "x@example.com", true);
        when(githubStrategy.fetchUserProfile("c", githubStrategy.redirectUri())).thenReturn(profile);
        UserOAuthIdentityPO occupied = new UserOAuthIdentityPO();
        occupied.setId(1L);
        occupied.setUserId(20L);
        when(identityMapper.selectOne(any())).thenReturn(occupied);

        assertThatThrownBy(() -> service.handleCallback("github", callbackReq("c", "s"), 10L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.OAUTH_IDENTITY_CONFLICT);

        // 正常绑定 -> 返回 action=BIND 且 auth=null
        mockStatePayload(new OAuthStatePayload(OAuthActionEnum.BIND, "GITHUB", 10L, "/"));
        when(identityMapper.selectOne(any())).thenReturn(null, (UserOAuthIdentityPO) null);
        when(userRoleMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(identityMapper.selectList(any())).thenReturn(Collections.emptyList());

        OAuthCallbackVO bound = service.handleCallback("github", callbackReq("c", "s"), 10L);
        assertThat(bound.getAction()).isEqualTo("BIND");
        assertThat(bound.getAuth()).isNull();
        assertThat(bound.getUser().getId()).isEqualTo(10L);
        verify(identityMapper).insert(any(UserOAuthIdentityPO.class));
    }

    @Test
    void unbindEnforcesLockoutProtectionEvenWhenPasswordSetWithoutVerifiedEmail() {
        UserOAuthIdentityPO ghBinding = new UserOAuthIdentityPO();
        ghBinding.setId(300L);
        ghBinding.setUserId(10L);
        ghBinding.setProvider("GITHUB");

        // 仅有 passwordHash 但没有已验证邮箱/手机且无其他 OAuth -> 严禁解绑！
        UserPO passwordOnlyUser = activeUser(10L, null, false, "$pbkdf2-sha256$120000$salt$hash");
        when(userMapper.selectById(10L)).thenReturn(passwordOnlyUser);
        when(identityMapper.selectList(any())).thenReturn(List.of(ghBinding));

        assertThatThrownBy(() -> service.unbind(10L, "github"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.OAUTH_UNBIND_LOCKOUT);
        verify(identityMapper, never()).update(any(), any());

        // 绑定已验证邮箱后允许解绑，并走 LambdaUpdateWrapper 软删除
        UserPO verifiedEmailUser = activeUser(10L, "safe@example.com", true, null);
        when(userMapper.selectById(10L)).thenReturn(verifiedEmailUser);
        when(userRoleMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(identityMapper.selectList(any())).thenReturn(List.of(ghBinding), Collections.emptyList());

        UserVO afterUnbind = service.unbind(10L, "github");
        assertThat(afterUnbind.getEmail()).isEqualTo("safe@example.com");
        assertThat(afterUnbind.getOauthBindings()).isEmpty();
        verify(identityMapper).update(eq(null), any());
    }

    @SuppressWarnings("unchecked")
    private void mockStatePayload(OAuthStatePayload payload) throws Exception {
        String json = objectMapper.writeValueAsString(payload);
        when(redisTemplate.execute(any(RedisScript.class), anyList())).thenReturn(json);
    }

    private static OAuthCallbackRequest callbackReq(String code, String state) {
        OAuthCallbackRequest req = new OAuthCallbackRequest();
        req.setCode(code);
        req.setState(state);
        return req;
    }

    private static OAuthUserProfile sampleProfile(
            String uid, String login, String name, String email, boolean verified) {
        return OAuthUserProfile.builder()
                .providerFamily(OAuthProviderFamilyEnum.GITHUB)
                .provider(OAuthProviderEnum.GITHUB)
                .providerAppId("gh_app_1")
                .providerUserId(uid)
                .username(login)
                .nickname(name)
                .avatarUrl("https://avatars.githubusercontent.com/u/" + uid)
                .email(email)
                .emailVerified(verified)
                .rawProfile(Map.of("id", uid))
                .build();
    }

    private static UserPO activeUser(Long id, String email, boolean verified, String passwordHash) {
        UserPO user = new UserPO();
        user.setId(id);
        user.setEmail(email);
        user.setEmailVerified(verified);
        user.setPhone(null);
        user.setPhoneVerified(false);
        user.setPasswordHash(passwordHash);
        user.setNickname("User_" + id);
        user.setStatus((short) 1);
        user.setDeleteFlag((short) 0);
        return user;
    }
}
