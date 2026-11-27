package com.mcc.webagent.controller;

import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.SiteAccessParam;
import com.mcc.webagent.service.SiteService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SiteAuthzController} 纯薄入口控制器单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class SiteAuthzControllerTest {

    private SiteService siteService;
    private JwtUtils jwtUtils;
    private SiteAuthzController controller;

    @BeforeEach
    void setUp() {
        WebAgentProperties props = new WebAgentProperties();
        props.getJwt().setSecret("unit-test-secret-key-at-least-32-bytes-long-123456");
        props.getJwt().setCookieName("access_token");
        jwtUtils = new JwtUtils(props);
        jwtUtils.init();
        siteService = mock(SiteService.class);
        controller = new SiteAuthzController(siteService, jwtUtils);
    }

    @Test
    void returnsNoContentWhenSiteServiceAuthorizesAndExtractsCookieToken() {
        when(siteService.authorizeSiteAccess(any(SiteAccessParam.class))).thenReturn(true);

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new Cookie("access_token", "jwt-cookie-value"));

        ResponseEntity<Void> resp = controller.authorize(req, "/sites/1/15/");
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ArgumentCaptor<SiteAccessParam> captor = ArgumentCaptor.forClass(SiteAccessParam.class);
        verify(siteService).authorizeSiteAccess(captor.capture());
        assertThat(captor.getValue().getOriginalUri()).isEqualTo("/sites/1/15/");
        assertThat(captor.getValue().getCookieToken()).isEqualTo("jwt-cookie-value");
    }

    @Test
    void returnsUnauthorizedWithoutRedirectWhenSiteServiceDenies() {
        when(siteService.authorizeSiteAccess(any(SiteAccessParam.class))).thenReturn(false);

        MockHttpServletRequest req = new MockHttpServletRequest();
        ResponseEntity<Void> resp = controller.authorize(req, "/sites/2/15/");

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getHeaders().getLocation()).isNull();
    }
}
