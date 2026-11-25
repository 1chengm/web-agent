package com.mcc.webagent.auth;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.auth.dto.UpdateUserRequestDTO;
import com.mcc.webagent.auth.entity.SysUserDO;
import com.mcc.webagent.auth.impl.UserServiceImpl;
import com.mcc.webagent.auth.mapper.SysUserMapper;
import com.mcc.webagent.auth.vo.UserVO;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.site.ObjectStoragePort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link UserServiceImpl} 账号字段修改与注销逻辑单元测试（不依赖真实数据库与 MinIO）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class UserServiceImplTest {

    private SysUserMapper mapper;
    private JwtService jwtService;
    private FileStorageStub fileStorage;
    private PasswordEncoder passwordEncoder;
    private UserServiceImpl userService;

    /**
     * 测试用文件存储桩，仅记录删除调用，避免真实访问 MinIO。
     */
    static class FileStorageStub implements com.mcc.webagent.file.FileStorageService {
        String lastDeletedUrl;

        @Override
        public com.mcc.webagent.common.dto.FileUploadVO upload(String dir, org.springframework.web.multipart.MultipartFile file) {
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
        public com.mcc.webagent.file.FileStorageService.StoredFile load(String objectKey) {
            throw new UnsupportedOperationException();
        }
    }

    @BeforeEach
    void setUp() {
        mapper = mock(SysUserMapper.class);
        jwtService = mock(JwtService.class);
        fileStorage = new FileStorageStub();
        passwordEncoder = new BCryptPasswordEncoder();
        // 初始化 MyBatis-Plus 实体的 Lambda 列缓存，便于在纯单测中使用 LambdaQueryWrapper
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), SysUserDO.class);
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("sysUserMapper", mapper);
        beanFactory.addBean("fileStorageService", fileStorage);
        userService = new UserServiceImpl(
                beanFactory.getBeanProvider(SysUserMapper.class),
                passwordEncoder,
                jwtService,
                beanFactory.getBeanProvider(com.mcc.webagent.file.FileStorageService.class));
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
        UpdateUserRequestDTO request = new UpdateUserRequestDTO();
        request.setAvatarUrl("http://cdn/new.png");

        UserVO vo = userService.updateUser(1L, request);

        assertThat(vo.getAvatarUrl()).isEqualTo("http://cdn/new.png");
        assertThat(fileStorage.lastDeletedUrl).isEqualTo("http://cdn/old.png");
        verify(mapper).updateById(any(SysUserDO.class));
    }

    @Test
    void blankAvatarUrlClearsAvatar() {
        when(mapper.selectById(1L)).thenReturn(sampleUser("dev_user", "http://cdn/old.png"));
        UpdateUserRequestDTO request = new UpdateUserRequestDTO();
        request.setAvatarUrl("");

        UserVO vo = userService.updateUser(1L, request);

        assertThat(vo.getAvatarUrl()).isNull();
    }

    @Test
    void updateUsernameRejectsOccupiedName() {
        when(mapper.selectById(1L)).thenReturn(sampleUser("dev_user", null));
        SysUserDO other = new SysUserDO();
        other.setId(2L);
        when(mapper.selectOne(any())).thenReturn(other);
        UpdateUserRequestDTO request = new UpdateUserRequestDTO();
        request.setUsername("taken_name");

        assertThatThrownBy(() -> userService.updateUser(1L, request))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Username already exists");
        verify(mapper, never()).updateById(any(SysUserDO.class));
    }

    @Test
    void updateUsernameRejectsTooLongName() {
        when(mapper.selectById(1L)).thenReturn(sampleUser("dev_user", null));
        UpdateUserRequestDTO request = new UpdateUserRequestDTO();
        request.setUsername("x".repeat(65));

        assertThatThrownBy(() -> userService.updateUser(1L, request))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void deleteUserDisablesAccountAndRevokesSessions() {
        SysUserDO userDO = sampleUser("dev_user", null);
        userDO.setPasswordHash(passwordEncoder.encode("Secret!2026"));
        when(mapper.selectById(1L)).thenReturn(userDO);

        var request = new com.mcc.webagent.auth.dto.DeleteUserRequestDTO();
        request.setPassword("Secret!2026");

        var result = userService.deleteUser(1L, "jti-1", request);

        assertThat(result.getDeleted()).isTrue();
        assertThat(userDO.getStatus()).isEqualTo((short) 0);
        assertThat(userDO.getUpdatedAt()).isNotNull();
        verify(jwtService).revokeUserSessions(1L);
        verify(jwtService).revokeSession("jti-1");
        verify(mapper).updateById(userDO);
    }

    @Test
    void deleteUserRejectsWrongPassword() {
        SysUserDO userDO = sampleUser("dev_user", null);
        userDO.setPasswordHash(passwordEncoder.encode("Secret!2026"));
        when(mapper.selectById(1L)).thenReturn(userDO);

        var request = new com.mcc.webagent.auth.dto.DeleteUserRequestDTO();
        request.setPassword("wrong-password");

        assertThatThrownBy(() -> userService.deleteUser(1L, "jti-1", request))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("密码不正确")
                .extracting(e -> ((ApiException) e).getStatus().value())
                .isEqualTo(400);
        verify(jwtService, never()).revokeUserSessions(any());
        assertThat(userDO.getStatus()).isEqualTo((short) 1);
    }

    @Test
    void deleteUserRejectsBlankPassword() {
        when(mapper.selectById(1L)).thenReturn(sampleUser("dev_user", null));

        assertThatThrownBy(() -> userService.deleteUser(
                1L, "jti-1", new com.mcc.webagent.auth.dto.DeleteUserRequestDTO()))
                .isInstanceOf(ApiException.class);
        verify(jwtService, never()).revokeUserSessions(any());
    }

    private static SysUserDO sampleUser(String username, String avatarUrl) {
        SysUserDO userDO = new SysUserDO();
        userDO.setId(1L);
        userDO.setUsername(username);
        userDO.setAvatarUrl(avatarUrl);
        userDO.setStatus((short) 1);
        return userDO;
    }
}