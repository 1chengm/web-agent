package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.MailPurposeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.PasswordHashUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.mapper.RoleMapper;
import com.mcc.webagent.mapper.UserMapper;
import com.mcc.webagent.mapper.UserOAuthIdentityMapper;
import com.mcc.webagent.mapper.UserRoleMapper;
import com.mcc.webagent.model.param.EmailCodeSendParam;
import com.mcc.webagent.model.param.EmailCodeVerifyParam;
import com.mcc.webagent.model.param.SendBindEmailCodeParam;
import com.mcc.webagent.model.param.UploadBytesParam;
import com.mcc.webagent.model.po.RolePO;
import com.mcc.webagent.model.po.UserOAuthIdentityPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.po.UserRolePO;
import com.mcc.webagent.model.request.BindEmailRequest;
import com.mcc.webagent.model.request.EmailCodeLoginRequest;
import com.mcc.webagent.model.request.EmailRegisterRequest;
import com.mcc.webagent.model.request.PasswordLoginRequest;
import com.mcc.webagent.model.request.ResetPasswordRequest;
import com.mcc.webagent.model.request.SendEmailCodeRequest;
import com.mcc.webagent.model.request.UpdatePasswordRequest;
import com.mcc.webagent.model.request.UpdateUserRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.EmailCodeSendVO;
import com.mcc.webagent.model.vo.FileUploadVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.service.EmailVerificationService;
import com.mcc.webagent.service.FileStorageService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.multipart.MultipartFile;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link UserServiceImpl} 邮箱注册、PBKDF2 密码登录、免密登录 404、密码重置/修改、邮箱绑定与个人资料更新单元测试。
 *
 * @author web-agent
 * @since 2026-12-04
 */
class UserServiceImplTest {

    private UserMapper userMapper;
    private RoleMapper roleMapper;
    private UserRoleMapper userRoleMapper;
    private UserOAuthIdentityMapper oauthIdentityMapper;
    private EmailVerificationService emailVerificationService;
    private JwtUtils jwtUtils;
    private FileStorageStub fileStorage;
    private UserServiceImpl userService;

    static class FileStorageStub implements FileStorageService {
        String lastDeletedUrl;

        @Override
        public FileUploadVO upload(String dirOrScene, MultipartFile file) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<FileUploadVO> uploadBatch(String dirOrScene, List<MultipartFile> files) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FileUploadVO uploadBytes(UploadBytesParam param) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void deleteByUrl(String url) {
            this.lastDeletedUrl = url;
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public StoredFile load(String objectKey) {
            throw new UnsupportedOperationException();
        }
    }

    @BeforeEach
    void setUp() {
        MybatisConfiguration config = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), UserPO.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), RolePO.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), UserRolePO.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), UserOAuthIdentityPO.class);

        userMapper = mock(UserMapper.class);
        roleMapper = mock(RoleMapper.class);
        userRoleMapper = mock(UserRoleMapper.class);
        oauthIdentityMapper = mock(UserOAuthIdentityMapper.class);
        emailVerificationService = mock(EmailVerificationService.class);
        fileStorage = new FileStorageStub();

        WebAgentProperties props = new WebAgentProperties();
        props.getJwt().setSecret("unit-test-secret-key-at-least-32-bytes-long-123456");
        props.getJwt().setTtlSeconds(3600L);
        jwtUtils = new JwtUtils(props);
        jwtUtils.init();

        when(userRoleMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(oauthIdentityMapper.selectList(any())).thenReturn(Collections.emptyList());

        UserAccountManager accountManager = new UserAccountManager(
                userMapper, roleMapper, userRoleMapper, oauthIdentityMapper);
        userService = new UserServiceImpl(
                accountManager,
                mock(com.mcc.webagent.manager.UserQuotaManager.class),
                mock(com.mcc.webagent.service.UserQuotaService.class),
                mock(com.mcc.webagent.service.UserModelProviderService.class),
                emailVerificationService,
                jwtUtils,
                fileStorage,
                props);
    }

    @Test
    void sendPublicEmailCodeValidatesPurposeAndReturns404ForUnregisteredLoginOrReset() {
        // LOGIN 未注册邮箱严格返回 404 USER_NOT_FOUND
        when(userMapper.selectOne(any())).thenReturn(null);
        SendEmailCodeRequest loginReq = new SendEmailCodeRequest();
        loginReq.setEmail("nobody@example.com");
        loginReq.setPurpose("LOGIN");

        assertThatThrownBy(() -> userService.sendPublicEmailCode(loginReq, "1.2.3.4"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("该邮箱尚未注册")
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.USER_NOT_FOUND);

        // RESET_PASSWORD 未注册邮箱同样严格返回 404
        SendEmailCodeRequest resetReq = new SendEmailCodeRequest();
        resetReq.setEmail("nobody@example.com");
        resetReq.setPurpose("RESET_PASSWORD");
        assertThatThrownBy(() -> userService.sendPublicEmailCode(resetReq, "1.2.3.4"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.USER_NOT_FOUND);

        // BIND_EMAIL 不可走公开接口
        SendEmailCodeRequest bindReq = new SendEmailCodeRequest();
        bindReq.setEmail("a@example.com");
        bindReq.setPurpose("BIND_EMAIL");
        assertThatThrownBy(() -> userService.sendPublicEmailCode(bindReq, "1.2.3.4"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.INVALID_PARAM);

        // REGISTER 正常下发
        SendEmailCodeRequest regReq = new SendEmailCodeRequest();
        regReq.setEmail("NewUser@Example.com");
        regReq.setPurpose("REGISTER");
        when(emailVerificationService.sendCode(new EmailCodeSendParam(MailPurposeEnum.REGISTER, "newuser@example.com", "1.2.3.4")))
                .thenReturn(new EmailCodeSendVO(60, 300));
        EmailCodeSendVO vo = userService.sendPublicEmailCode(regReq, "1.2.3.4");
        assertThat(vo.getCooldownSeconds()).isEqualTo(60);
    }

    @Test
    void registerVerifiesCodeHashesPasswordAssignsUserRoleAndDefaultsNickname() {
        when(userMapper.selectOne(any())).thenReturn(null);
        RolePO userRole = new RolePO();
        userRole.setId(1L);
        userRole.setCode("USER");
        userRole.setStatus((short) 1);
        when(roleMapper.selectOne(any())).thenReturn(userRole);

        doAnswer(inv -> {
            UserPO inserted = inv.getArgument(0);
            inserted.setId(42L);
            assertThat(inserted.getEmail()).isEqualTo("alice@example.com");
            assertThat(inserted.getEmailVerified()).isTrue();
            assertThat(inserted.getNickname()).isEqualTo("alice");
            assertThat(inserted.getPasswordHash()).startsWith("$pbkdf2-sha256$120000$");
            assertThat(inserted.getLastLoginAt()).isNotNull();
            return 1;
        }).when(userMapper).insert(any(UserPO.class));

        EmailRegisterRequest req = new EmailRegisterRequest();
        req.setEmail("  Alice@Example.com ");
        req.setCode("123456");
        req.setPassword("Secret!2026");

        AuthVO auth = userService.register(req);

        verify(emailVerificationService).verifyAndConsume(
                new EmailCodeVerifyParam(MailPurposeEnum.REGISTER, "alice@example.com", "123456"));
        verify(userRoleMapper).insert(any(UserRolePO.class));
        assertThat(jwtUtils.parseUserId(auth.getToken())).contains(42L);
        assertThat(auth.getUser().getEmail()).isEqualTo("alice@example.com");
        assertThat(auth.getUser().getNickname()).isEqualTo("alice");
        assertThat(auth.getUser().getHasPassword()).isTrue();
    }

    @Test
    void loginVerifiesPbkdf2PasswordUpdatesLastLoginAndRejectsInvalidOrDisabled() {
        UserPO user = sampleUser(1L, "bob@example.com", "Bob", null);
        user.setPasswordHash(PasswordHashUtils.hash("Pass1234"));
        when(userMapper.selectOne(any())).thenReturn(user);

        PasswordLoginRequest ok = new PasswordLoginRequest();
        ok.setAccount("  BOB@example.com ");
        ok.setPassword("Pass1234");
        AuthVO auth = userService.login(ok);

        assertThat(jwtUtils.parseUserId(auth.getToken())).contains(1L);
        verify(userMapper).updateById(any(UserPO.class));

        PasswordLoginRequest wrong = new PasswordLoginRequest();
        wrong.setAccount("bob@example.com");
        wrong.setPassword("WrongPass");
        assertThatThrownBy(() -> userService.login(wrong))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.UNAUTHORIZED);

        user.setStatus((short) 0);
        assertThatThrownBy(() -> userService.login(ok))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.USER_DISABLED);
    }

    @Test
    void loginByEmailCodeReturns404ForUnregisteredAndSucceedsForRegisteredUser() {
        when(userMapper.selectOne(any())).thenReturn(null);
        EmailCodeLoginRequest missingReq = new EmailCodeLoginRequest();
        missingReq.setEmail("ghost@example.com");
        missingReq.setCode("123456");

        assertThatThrownBy(() -> userService.loginByEmailCode(missingReq))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("该邮箱尚未注册")
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.USER_NOT_FOUND);
        verify(emailVerificationService, never()).verifyAndConsume(any());

        UserPO registered = sampleUser(7L, "alice@example.com", "Alice", null);
        when(userMapper.selectOne(any())).thenReturn(registered);
        EmailCodeLoginRequest okReq = new EmailCodeLoginRequest();
        okReq.setEmail("alice@example.com");
        okReq.setCode("654321");

        AuthVO auth = userService.loginByEmailCode(okReq);
        verify(emailVerificationService).verifyAndConsume(
                new EmailCodeVerifyParam(MailPurposeEnum.LOGIN, "alice@example.com", "654321"));
        assertThat(jwtUtils.parseUserId(auth.getToken())).contains(7L);
        verify(userMapper).updateById(any(UserPO.class));
    }

    @Test
    void resetPasswordVerifiesCodeAndUpdatesHash() {
        UserPO user = sampleUser(5L, "reset@example.com", "Reset", null);
        when(userMapper.selectOne(any())).thenReturn(user);

        ResetPasswordRequest req = new ResetPasswordRequest();
        req.setEmail("reset@example.com");
        req.setCode("888888");
        req.setNewPassword("NewSecret99");

        userService.resetPassword(req);
        verify(emailVerificationService).verifyAndConsume(
                new EmailCodeVerifyParam(MailPurposeEnum.RESET_PASSWORD, "reset@example.com", "888888"));
        verify(userMapper).updateById(any(UserPO.class));
    }

    @Test
    void updatePasswordSupportsInitialSetupAndEnforcesOldPasswordWhenPresent() {
        // 纯 OAuth 无密码用户可直接设初始密码
        UserPO oauthOnly = sampleUser(2L, null, "OAuthDev", null);
        oauthOnly.setPasswordHash(null);
        when(userMapper.selectById(2L)).thenReturn(oauthOnly);

        UpdatePasswordRequest initReq = new UpdatePasswordRequest();
        initReq.setNewPassword("FirstPass123");
        UserVO vo = userService.updatePassword(2L, initReq);
        assertThat(vo.getHasPassword()).isTrue();
        assertThat(PasswordHashUtils.verify("FirstPass123", oauthOnly.getPasswordHash())).isTrue();

        // 已有密码用户改密必须校验原密码
        UpdatePasswordRequest badOld = new UpdatePasswordRequest();
        badOld.setOldPassword("WrongOld");
        badOld.setNewPassword("SecondPass123");
        assertThatThrownBy(() -> userService.updatePassword(2L, badOld))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.INVALID_PASSWORD);

        UpdatePasswordRequest okChange = new UpdatePasswordRequest();
        okChange.setOldPassword("FirstPass123");
        okChange.setNewPassword("SecondPass123");
        userService.updatePassword(2L, okChange);
        assertThat(PasswordHashUtils.verify("SecondPass123", oauthOnly.getPasswordHash())).isTrue();
    }

    @Test
    void updateProfileUpdatesNicknameAndAvatarAndRejectsDisabledUser() {
        UserPO user = sampleUser(1L, "dev@example.com", "OldNick", "http://cdn/old.png");
        when(userMapper.selectById(1L)).thenReturn(user);

        UpdateUserRequest req = new UpdateUserRequest();
        req.setNickname("NewNick");
        req.setAvatarUrl("http://cdn/new.png");
        UserVO vo = userService.updateUser(1L, req);

        assertThat(vo.getNickname()).isEqualTo("NewNick");
        assertThat(vo.getAvatarUrl()).isEqualTo("http://cdn/new.png");
        assertThat(fileStorage.lastDeletedUrl).isEqualTo("http://cdn/old.png");

        // 传空字符串清除头像
        UpdateUserRequest clearAvatar = new UpdateUserRequest();
        clearAvatar.setAvatarUrl("");
        UserVO cleared = userService.updateUser(1L, clearAvatar);
        assertThat(cleared.getAvatarUrl()).isNull();

        // 禁用用户访问个人资料被拒绝
        user.setStatus((short) 0);
        assertThatThrownBy(() -> userService.getUser(1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.USER_DISABLED);
    }

    @Test
    void bindEmailChecksConflictAndVerifiesBindCode() {
        UserPO me = sampleUser(1L, null, "GitHubUser", null);
        me.setEmailVerified(false);
        when(userMapper.selectById(1L)).thenReturn(me);

        // 邮箱被他人占用 -> 409
        UserPO other = sampleUser(2L, "taken@example.com", "Other", null);
        when(userMapper.selectOne(any())).thenReturn(other);
        assertThatThrownBy(() -> userService.sendBindEmailCode(new SendBindEmailCodeParam(1L, "taken@example.com", "1.1.1.1")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.EMAIL_EXISTS);

        // 空闲邮箱正常绑定
        when(userMapper.selectOne(any())).thenReturn(null);
        BindEmailRequest bindReq = new BindEmailRequest();
        bindReq.setEmail("MyNew@Example.com");
        bindReq.setCode("999999");

        UserVO bound = userService.bindEmail(1L, bindReq);
        verify(emailVerificationService).verifyAndConsume(
                new EmailCodeVerifyParam(MailPurposeEnum.BIND_EMAIL, "mynew@example.com", "999999"));
        assertThat(bound.getEmail()).isEqualTo("mynew@example.com");
        assertThat(bound.getEmailVerified()).isTrue();
    }

    private static UserPO sampleUser(Long id, String email, String nickname, String avatarUrl) {
        UserPO user = new UserPO();
        user.setId(id);
        user.setEmail(email);
        user.setEmailVerified(email != null);
        user.setPhone(null);
        user.setPhoneVerified(false);
        user.setNickname(nickname);
        user.setAvatarUrl(avatarUrl);
        user.setStatus((short) 1);
        user.setDeleteFlag((short) 0);
        return user;
    }
}
