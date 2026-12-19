package com.mcc.webagent.config;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.RoleCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.manager.UserAccountManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminRoleInterceptorTest {

    @Mock
    private UserAccountManager userAccountManager;

    @AfterEach
    void tearDown() {
        UserContextUtils.clear();
    }

    @Test
    void preHandle_allowsAdminUser() {
        UserContextUtils.setUserId(42L);
        when(userAccountManager.hasRole(42L, RoleCodeEnum.ADMIN)).thenReturn(true);

        AdminRoleInterceptor interceptor = new AdminRoleInterceptor(userAccountManager);
        boolean ok = interceptor.preHandle(new MockHttpServletRequest("GET", "/api/admin/skills"),
                new MockHttpServletResponse(), new Object());

        assertThat(ok).isTrue();
    }

    @Test
    void preHandle_forbidsRegularUser() {
        UserContextUtils.setUserId(99L);
        when(userAccountManager.hasRole(99L, RoleCodeEnum.ADMIN)).thenReturn(false);

        AdminRoleInterceptor interceptor = new AdminRoleInterceptor(userAccountManager);

        assertThatThrownBy(() -> interceptor.preHandle(new MockHttpServletRequest("GET", "/api/admin/skills"),
                new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);
    }
}
