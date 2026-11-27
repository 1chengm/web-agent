package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.SysUserMapper;
import com.mcc.webagent.model.dto.UserAuthDTO;
import com.mcc.webagent.model.po.SysUserPO;
import com.mcc.webagent.model.request.DeleteUserRequest;
import com.mcc.webagent.model.request.UpdateUserRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.FileUploadVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.service.FileStorageService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link UserServiceImpl} 注册、MD5 登录、账号资料修改与逻辑注销单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class UserServiceImplTest {

    private SysUserMapper mapper;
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
        mapper = mock(SysUserMapper.class);
        WebAgentProperties props = new WebAgentProperties();
        props.getJwt().setSecret("unit-test-secret-key-at-least-32-bytes-long-123456");
        props.getJwt().setTtlSeconds(3600L);
        jwtUtils = new JwtUtils(props);
        jwtUtils.init();
        fileStorage = new FileStorageStub();

        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), SysUserPO.class);
        userService = new UserServiceImpl(mapper, jwtUtils, fileStorage);
    }

    @Test
    void registerHashesPasswordWithMd5AndIssuesJwt() {
        when(mapper.selectOne(any())).thenReturn(null);
        doAnswer(invocation -> {
            SysUserPO inserted = invocation.getArgument(0);
            inserted.setId(42L);
            return 1;
        }).when(mapper).insert(any(SysUserPO.class));

        UserAuthDTO request = new UserAuthDTO();
        request.setUsername("alice");
        request.setPassword("Secret!2026");

        AuthVO auth = userService.register(request);

        assertThat(auth.getToken()).isNotBlank();
        assertThat(jwtUtils.parseUserId(auth.getToken())).contains(42L);
        assertThat(auth.getUser().getId()).isEqualTo(42L);
        assertThat(auth.getUser().getUsername()).isEqualTo("alice");
    }

    @Test
    void loginVerifiesMd5PasswordAndRejectsInvalidOrDisabledUser() {
        SysUserPO userPO = sampleUser("bob", null);
        userPO.setPasswordHash(UserServiceImpl.md5Hex("Pass1234"));
        when(mapper.selectOne(any())).thenReturn(userPO);

        UserAuthDTO okReq = new UserAuthDTO();
        okReq.setUsername("bob");
        okReq.setPassword("Pass1234");
        AuthVO auth = userService.login(okReq);
        assertThat(auth.getToken()).isNotBlank();
        assertThat(jwtUtils.parseUserId(auth.getToken())).contains(1L);

        UserAuthDTO badPass = new UserAuthDTO();
        badPass.setUsername("bob");
        badPass.setPassword("wrong");
        assertThatThrownBy(() -> userService.login(badPass))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.UNAUTHORIZED);

        userPO.setStatus((short) 0);
        assertThatThrownBy(() -> userService.login(okReq))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.UNAUTHORIZED);
    }

    @Test
    void getProfileReturnsAvatarUrl() {
        when(mapper.selectById(1L)).thenReturn(sampleUser("dev_user", "http://cdn/old.png"));

        UserVO vo = userService.getUser(1L);

        assertThat(vo.getUsername()).isEqualTo("dev_user");
        assertThat(vo.getAvatarUrl()).isEqualTo("http://cdn/old.png");
    }

    @Test
    void updateAvatarDeletesReplacedObjectAfterPersist() {
        when(mapper.selectById(1L)).thenReturn(sampleUser("dev_user", "http://cdn/old.png"));
        UpdateUserRequest request = new UpdateUserRequest();
        request.setAvatarUrl("http://cdn/new.png");

        UserVO vo = userService.updateUser(1L, request);

        assertThat(vo.getAvatarUrl()).isEqualTo("http://cdn/new.png");
        assertThat(fileStorage.lastDeletedUrl).isEqualTo("http://cdn/old.png");
        verify(mapper).updateById(any(SysUserPO.class));
    }

    @Test
    void blankAvatarUrlClearsAvatar() {
        when(mapper.selectById(1L)).thenReturn(sampleUser("dev_user", "http://cdn/old.png"));
        UpdateUserRequest request = new UpdateUserRequest();
        request.setAvatarUrl("");

        UserVO vo = userService.updateUser(1L, request);

        assertThat(vo.getAvatarUrl()).isNull();
    }

    @Test
    void updateUsernameRejectsOccupiedName() {
        when(mapper.selectById(1L)).thenReturn(sampleUser("dev_user", null));
        SysUserPO other = new SysUserPO();
        other.setId(2L);
        when(mapper.selectOne(any())).thenReturn(other);
        UpdateUserRequest request = new UpdateUserRequest();
        request.setUsername("taken_name");

        assertThatThrownBy(() -> userService.updateUser(1L, request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Username already exists");
        verify(mapper, never()).updateById(any(SysUserPO.class));
    }

    @Test
    void updateUsernameRejectsTooLongName() {
        when(mapper.selectById(1L)).thenReturn(sampleUser("dev_user", null));
        UpdateUserRequest request = new UpdateUserRequest();
        request.setUsername("x".repeat(65));

        assertThatThrownBy(() -> userService.updateUser(1L, request))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void deleteUserDisablesAccountAfterMd5Verification() {
        SysUserPO userPO = sampleUser("dev_user", null);
        userPO.setPasswordHash(UserServiceImpl.md5Hex("Secret!2026"));
        when(mapper.selectById(1L)).thenReturn(userPO);

        DeleteUserRequest request = new DeleteUserRequest();
        request.setPassword("Secret!2026");

        var result = userService.deleteUser(1L, request);

        assertThat(result.getDeleted()).isTrue();
        assertThat(userPO.getStatus()).isEqualTo((short) 0);
        assertThat(userPO.getUpdatedAt()).isNotNull();
        verify(mapper).updateById(userPO);
    }

    @Test
    void deleteUserRejectsWrongPassword() {
        SysUserPO userPO = sampleUser("dev_user", null);
        userPO.setPasswordHash(UserServiceImpl.md5Hex("Secret!2026"));
        when(mapper.selectById(1L)).thenReturn(userPO);

        DeleteUserRequest request = new DeleteUserRequest();
        request.setPassword("wrong-password");

        assertThatThrownBy(() -> userService.deleteUser(1L, request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("密码不正确")
                .extracting(e -> ((BusinessException) e).getStatus().value())
                .isEqualTo(400);
        assertThat(userPO.getStatus()).isEqualTo((short) 1);
    }

    @Test
    void deleteUserRejectsBlankPassword() {
        when(mapper.selectById(1L)).thenReturn(sampleUser("dev_user", null));

        assertThatThrownBy(() -> userService.deleteUser(1L, new DeleteUserRequest()))
                .isInstanceOf(BusinessException.class);
    }

    private static SysUserPO sampleUser(String username, String avatarUrl) {
        SysUserPO userPO = new SysUserPO();
        userPO.setId(1L);
        userPO.setUsername(username);
        userPO.setAvatarUrl(avatarUrl);
        userPO.setStatus((short) 1);
        return userPO;
    }
}
