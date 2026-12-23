package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.QuotaResourceEnum;
import com.mcc.webagent.common.enums.RoleCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.config.AuthTokenInterceptor;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.manager.UserQuotaManager;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.po.UserQuotaPO;
import com.mcc.webagent.model.request.UpdateUserStatusRequest;
import com.mcc.webagent.model.vo.UserPageVO;
import com.mcc.webagent.model.vo.UserSummaryVO;
import com.mcc.webagent.service.EmailVerificationService;
import com.mcc.webagent.service.FileStorageService;
import com.mcc.webagent.service.UserModelProviderService;
import com.mcc.webagent.service.UserQuotaService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 通用用户管理与禁用账号实时阻断既有 JWT 单元测试。
 */
class UserManageAndAuthLockoutTest {

    private UserAccountManager accountManager;
    private UserQuotaManager quotaManager;
    private UserServiceImpl userService;
    private JwtUtils jwtUtils;
    private AuthTokenInterceptor interceptor;

    @BeforeEach
    void setUp() {
        WebAgentProperties props = new WebAgentProperties();
        props.getJwt().setSecret("lockout-test-secret-key-at-least-32-bytes-long-001");
        props.getJwt().setTtlSeconds(3600L);
        jwtUtils = new JwtUtils(props);
        jwtUtils.init();

        accountManager = Mockito.mock(UserAccountManager.class);
        quotaManager = Mockito.mock(UserQuotaManager.class);
        userService = new UserServiceImpl(
                accountManager,
                quotaManager,
                Mockito.mock(UserQuotaService.class),
                Mockito.mock(UserModelProviderService.class),
                Mockito.mock(EmailVerificationService.class),
                jwtUtils,
                Mockito.mock(FileStorageService.class),
                props);
        interceptor = new AuthTokenInterceptor(jwtUtils, accountManager);
    }

    @AfterEach
    void tearDown() {
        UserContextUtils.clear();
    }

    @Test
    void listUsersAssemblesRolesAndQuotaWithoutNPlusOne() {
        UserPO u1 = new UserPO();
        u1.setId(1L);
        u1.setEmail("alice@example.com");
        u1.setNickname("Alice");
        u1.setStatus((short) 1);

        UserQuotaPO q1 = new UserQuotaPO();
        q1.setUserId(1L);
        q1.setResourceCode(QuotaResourceEnum.LLM_TOKEN.getCode());
        q1.setQuotaTier(2);
        q1.setTotalAmount(50_000_000L);
        q1.setFrozenAmount(50_000L);
        q1.setUsedAmount(1_000_000L);

        when(quotaManager.listUserIdsByTier("LLM_TOKEN", 2)).thenReturn(List.of(1L));
        when(accountManager.countUsers("alice", (short) 1, List.of(1L))).thenReturn(1L);
        when(accountManager.listUsersPage("alice", (short) 1, List.of(1L), 1, 20)).thenReturn(List.of(u1));
        when(accountManager.mapRoleCodesByUserIds(List.of(1L))).thenReturn(Map.of(1L, List.of("USER", "ADMIN")));
        when(quotaManager.mapQuotasByUserIds(List.of(1L), "LLM_TOKEN")).thenReturn(Map.of(1L, q1));

        UserPageVO page = userService.listUsers("alice", 2, (short) 1, 1, 20);
        assertThat(page.getTotal()).isEqualTo(1L);
        assertThat(page.getItems()).hasSize(1);
        UserSummaryVO item = page.getItems().get(0);
        assertThat(item.getQuotaTier()).isEqualTo(2);
        assertThat(item.getAvailableAmount()).isEqualTo(48_950_000L);
        assertThat(item.getRoles()).containsExactly("USER", "ADMIN");
    }

    @Test
    void preventsDisablingSelfAndLastActiveAdmin() {
        UserPO selfAdmin = new UserPO();
        selfAdmin.setId(1L);
        selfAdmin.setStatus((short) 1);
        when(accountManager.findUserById(1L)).thenReturn(selfAdmin);

        UpdateUserStatusRequest disableSelf = new UpdateUserStatusRequest();
        disableSelf.setUserId(1L);
        disableSelf.setStatus((short) 0);
        assertThatThrownBy(() -> userService.updateUserStatus(1L, disableSelf))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("禁止禁用当前正在操作的管理员");

        UserPO soleAdmin = new UserPO();
        soleAdmin.setId(2L);
        soleAdmin.setStatus((short) 1);
        when(accountManager.findUserById(2L)).thenReturn(soleAdmin);
        when(accountManager.listRoleCodesByUserId(2L)).thenReturn(List.of("ADMIN"));
        when(accountManager.countActiveUsersWithRole(RoleCodeEnum.ADMIN)).thenReturn(1L);

        UpdateUserStatusRequest disableLastAdmin = new UpdateUserStatusRequest();
        disableLastAdmin.setUserId(2L);
        disableLastAdmin.setStatus((short) 0);
        assertThatThrownBy(() -> userService.updateUserStatus(99L, disableLastAdmin))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("禁止禁用最后一位管理员");

        // 禁用普通用户成功
        UserPO normalUser = new UserPO();
        normalUser.setId(3L);
        normalUser.setStatus((short) 1);
        when(accountManager.findUserById(3L)).thenReturn(normalUser);
        when(accountManager.listRoleCodesByUserId(3L)).thenReturn(List.of("USER"));
        UpdateUserStatusRequest disableNormal = new UpdateUserStatusRequest();
        disableNormal.setUserId(3L);
        disableNormal.setStatus((short) 0);
        UserSummaryVO updated = userService.updateUserStatus(1L, disableNormal);
        assertThat(updated.getStatus()).isEqualTo((short) 0);
        verify(accountManager).updateUser(any());
    }

    @Test
    void disabledUserJwtIsImmediatelyRejectedByAuthInterceptor() {
        String token = jwtUtils.generateToken(77L);
        when(accountManager.findActiveUserById(eq(77L)))
                .thenThrow(BusinessException.of(ErrorCodeEnum.USER_DISABLED));

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/users/profile");
        req.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);

        assertThatThrownBy(() -> interceptor.preHandle(req, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.USER_DISABLED);
        assertThat(UserContextUtils.getUserId()).isNull();
    }
}
