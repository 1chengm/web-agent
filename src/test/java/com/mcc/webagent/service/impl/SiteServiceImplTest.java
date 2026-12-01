package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.SitePathUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.DeployVersionMapper;
import com.mcc.webagent.mapper.SiteMapper;
import com.mcc.webagent.model.param.SiteAccessParam;
import com.mcc.webagent.model.po.SitePO;
import com.mcc.webagent.strategy.site.LinuxAtomicSymlinkStrategy;
import com.mcc.webagent.strategy.site.WindowsCopyLinkStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link SiteServiceImpl#authorizeSiteAccess(SiteAccessParam)} 与 {@link SitePathUtils} 鉴权流水线单元测试。
 *
 * @author web-agent
 * @since 2026-11-27
 */
class SiteServiceImplTest {

    @TempDir
    Path tempDir;

    private JwtUtils jwtUtils;
    private WebAgentProperties properties;
    private SiteMapper siteMapper;
    private DeployVersionMapper deployVersionMapper;
    private SiteServiceImpl siteService;

    @BeforeEach
    void setUp() {
        properties = new WebAgentProperties();
        properties.getJwt().setSecret("unit-test-secret-key-at-least-32-bytes-long-123456");
        properties.getJwt().setTtlSeconds(604800L);
        properties.getJwt().setCookieName("access_token");
        properties.getSite().setRootDir(tempDir.toString());

        jwtUtils = new JwtUtils(properties);
        jwtUtils.init();
        siteMapper = mock(SiteMapper.class);
        deployVersionMapper = mock(DeployVersionMapper.class);
        siteService = new SiteServiceImpl(
                siteMapper, deployVersionMapper, new LinuxAtomicSymlinkStrategy(), jwtUtils, properties);
    }

    @Test
    void authorizesOwnerAndBlocksCrossUserAndUnsafeUris() {
        String token = jwtUtils.generateToken(1L, "alice");

        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/1/15/", token))).isTrue();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites-preview/1/15/v2/assets/app.js", token)))
                .isTrue();

        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/2/15/", token))).isFalse();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/10/1/", token))).isFalse();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites-preview/2/1/v1/", token))).isFalse();

        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam(null, token))).isFalse();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/api/sites", token))).isFalse();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/../1/1/", token))).isFalse();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/1/abc/", token))).isFalse();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites-preview/1/15/v1-src/package.json", token)))
                .isFalse();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/1/15/%2e%2e/secret", token))).isFalse();
        assertThat(SitePathUtils.extractAuthorizedPathUserId("/sites/42/7/index.html?v=1#top")).contains(42L);
    }

    @Test
    void rejectsTamperedTokenAndMissingCookie() {
        String token = jwtUtils.generateToken(7L, "bob");
        String tampered = tamperSignature(token);

        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/7/1/", tampered))).isFalse();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/7/1/", null))).isFalse();
    }

    @Test
    void allowsPublicAccessToPublishedLiveAndPreviewWhileKeepingDraftsPrivate() throws Exception {
        Path siteDir = SitePathUtils.siteDir(properties.getSite(), 2L, 11L);
        Path v1Dir = Files.createDirectories(siteDir.resolve("v1"));
        Files.createDirectories(siteDir.resolve("v2"));
        Files.createDirectories(siteDir.resolve("v1-src"));

        Path current = siteDir.resolve("current");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(current, Path.of("v1"));
            symlinkCreated = true;
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            Files.createDirectories(current);
        }
        assertThat(Files.isDirectory(v1Dir)).isTrue();

        if (!symlinkCreated) {
            siteService = new SiteServiceImpl(
                    siteMapper, deployVersionMapper, new WindowsCopyLinkStrategy(), jwtUtils, properties);
            SitePO published = new SitePO();
            published.setId(11L);
            published.setUserId(2L);
            published.setCurrentVersion(1);
            when(siteMapper.selectById(11L)).thenReturn(published);
        }

        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/2/11/", null))).isTrue();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/2/11/assets/app.js", null))).isTrue();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites-preview/2/11/v1/", null))).isTrue();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites-preview/2/11/v1/assets/app.js", null)))
                .isTrue();

        String otherUserToken = jwtUtils.generateToken(9L, "visitor");
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites/2/11/", otherUserToken))).isTrue();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites-preview/2/11/v1/", otherUserToken)))
                .isTrue();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites-preview/2/11/v2/", otherUserToken)))
                .isFalse();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites-preview/2/11/v2/", null))).isFalse();
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites-preview/2/11/v1-src/package.json", null)))
                .isFalse();

        String ownerToken = jwtUtils.generateToken(2L, "owner");
        assertThat(siteService.authorizeSiteAccess(new SiteAccessParam("/sites-preview/2/11/v2/", ownerToken)))
                .isTrue();
    }

    private static String tamperSignature(String token) {
        String[] parts = token.split("\\.");
        String signature = parts[2];
        int index = signature.length() / 2;
        char original = signature.charAt(index);
        char replacement = original == 'A' ? 'B' : 'A';
        parts[2] = signature.substring(0, index) + replacement + signature.substring(index + 1);
        return String.join(".", parts);
    }
}
