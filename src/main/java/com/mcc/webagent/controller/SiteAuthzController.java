package com.mcc.webagent.controller;

import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.model.param.SiteAccessParam;
import com.mcc.webagent.service.SiteService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Nginx {@code auth_request /_authz} 内部鉴权纯薄控制器。
 * 鉴权业务全部下沉至 {@link SiteService#authorizeSiteAccess(SiteAccessParam)}。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RestController
@RequiredArgsConstructor
public class SiteAuthzController {

    private final SiteService siteService;
    private final JwtUtils jwtUtils;

    @GetMapping("/internal/site-authz")
    public ResponseEntity<Void> authorize(
            HttpServletRequest request,
            @RequestHeader(value = HttpHeaderConstant.X_ORIGINAL_URI, required = false) String originalUri) {
        SiteAccessParam param = new SiteAccessParam(originalUri, jwtUtils.extractCookieToken(request));
        return siteService.authorizeSiteAccess(param)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
}
