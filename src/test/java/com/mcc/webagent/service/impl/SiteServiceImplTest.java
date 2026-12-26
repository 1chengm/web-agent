package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.SitePathUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.DeployVersionMapper;
import com.mcc.webagent.mapper.SiteMapper;
import com.mcc.webagent.model.po.SitePO;
import com.mcc.webagent.model.vo.SiteVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link SiteServiceImpl} 与 {@link SitePathUtils} 单元测试。
 *
 * @author web-agent
 * @since 2026-11-27
 */
class SiteServiceImplTest {

    private WebAgentProperties properties;
    private SiteMapper siteMapper;
    private DeployVersionMapper deployVersionMapper;
    private SiteServiceImpl siteService;

    @BeforeEach
    void setUp() {
        properties = new WebAgentProperties();
        siteMapper = mock(SiteMapper.class);
        deployVersionMapper = mock(DeployVersionMapper.class);
        siteService = new SiteServiceImpl(siteMapper, deployVersionMapper, properties);
    }

    @Test
    void buildsSiteUrlsWithConfiguredSandboxOriginAndRelativeFallback() {
        assertThat(SitePathUtils.previewUrl(properties.getSite(), 3L, 21L, 4))
                .isEqualTo("/sites-preview/3/21/v4/");
        assertThat(SitePathUtils.publishUrl(properties.getSite(), 3L, 21L))
                .isEqualTo("/sites/3/21/");

        properties.getSite().setSandboxOrigin("https://sandbox.epsilon.beauty/");
        assertThat(SitePathUtils.previewUrl(properties.getSite(), 3L, 21L, 4))
                .isEqualTo("https://sandbox.epsilon.beauty/sites-preview/3/21/v4/");
        assertThat(SitePathUtils.publishUrl(properties.getSite(), 3L, 21L))
                .isEqualTo("https://sandbox.epsilon.beauty/sites/3/21/");
    }

    @Test
    void getSiteChecksOwnershipAndPopulatesSandboxUrls() {
        properties.getSite().setSandboxOrigin("https://sandbox.epsilon.beauty");

        SitePO sitePO = new SitePO();
        sitePO.setId(15L);
        sitePO.setUserId(7L);
        sitePO.setTitle("Demo");
        sitePO.setPreviewVersion(2);
        sitePO.setCurrentVersion(1);
        when(siteMapper.selectById(15L)).thenReturn(sitePO);

        SiteVO vo = siteService.getSite(7L, 15L);
        assertThat(vo.getPreviewUrl()).isEqualTo("https://sandbox.epsilon.beauty/sites-preview/7/15/v2/");
        assertThat(vo.getPublishUrl()).isEqualTo("https://sandbox.epsilon.beauty/sites/7/15/");

        assertThatThrownBy(() -> siteService.getSite(8L, 15L))
                .isInstanceOf(BusinessException.class);
    }
}
