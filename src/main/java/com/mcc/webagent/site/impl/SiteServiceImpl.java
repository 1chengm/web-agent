package com.mcc.webagent.site.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.mcc.webagent.common.BeanCopyUtils;
import com.mcc.webagent.common.constant.SiteConsts;
import com.mcc.webagent.common.enums.SandboxProfileEnum;
import com.mcc.webagent.common.enums.SiteStatusEnum;
import com.mcc.webagent.site.PublishService;
import com.mcc.webagent.site.SiteService;
import com.mcc.webagent.site.SiteUrlBuilder;
import com.mcc.webagent.site.entity.DeployVersionDO;
import com.mcc.webagent.site.entity.SiteDO;
import com.mcc.webagent.site.mapper.DeployVersionMapper;
import com.mcc.webagent.site.mapper.SiteMapper;
import com.mcc.webagent.site.vo.DeployVersionVO;
import com.mcc.webagent.site.vo.SiteVO;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link SiteService} 默认实现：通过 {@link BeanCopyUtils} 属性拷贝完成 DO 到 VO 转换。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
public class SiteServiceImpl implements SiteService {

    private final SiteMapper siteMapper;
    private final DeployVersionMapper deployVersionMapper;
    private final PublishService publishService;
    private final SiteUrlBuilder urlBuilder;

    @Autowired
    public SiteServiceImpl(
            ObjectProvider<SiteMapper> siteMapperProvider,
            ObjectProvider<DeployVersionMapper> deployVersionMapperProvider,
            PublishService publishService,
            SiteUrlBuilder urlBuilder) {
        this(
                siteMapperProvider.getIfAvailable(),
                deployVersionMapperProvider.getIfAvailable(),
                publishService,
                urlBuilder);
    }

    public SiteServiceImpl(
            SiteMapper siteMapper,
            DeployVersionMapper deployVersionMapper,
            PublishService publishService,
            SiteUrlBuilder urlBuilder) {
        this.siteMapper = siteMapper;
        this.deployVersionMapper = deployVersionMapper;
        this.publishService = publishService;
        this.urlBuilder = urlBuilder;
    }

    @Override
    public SiteDO createForConversation(Long userId, Long conversationId, String title) {
        SiteMapper mapper = requireSiteMapper();
        OffsetDateTime now = OffsetDateTime.now();
        SiteDO siteDO = new SiteDO();
        siteDO.setUserId(userId);
        siteDO.setConversationId(conversationId);
        siteDO.setTitle(title != null && !title.isBlank() ? title : SiteConsts.DEFAULT_SITE_TITLE);
        siteDO.setStatus(SiteStatusEnum.EMPTY.getCode());
        siteDO.setCreatedAt(now);
        siteDO.setUpdatedAt(now);
        mapper.insert(siteDO);

        siteDO.setWorkspaceRef(SandboxProfileEnum.WEB_APP.deriveSessionId(siteDO.getId()));
        mapper.updateById(siteDO);
        return siteDO;
    }

    @Override
    public SiteDO findByConversationId(Long conversationId) {
        if (siteMapper == null || conversationId == null) {
            return null;
        }
        return siteMapper.selectOne(
                new LambdaQueryWrapper<SiteDO>().eq(SiteDO::getConversationId, conversationId));
    }

    @Override
    public List<SiteVO> listSites(Long userId) {
        List<SiteDO> sites = requireSiteMapper().selectList(
                new LambdaQueryWrapper<SiteDO>()
                        .eq(SiteDO::getUserId, userId)
                        .orderByDesc(SiteDO::getUpdatedAt)
                        .orderByDesc(SiteDO::getId));
        List<SiteVO> result = new ArrayList<>(sites.size());
        for (SiteDO site : sites) {
            result.add(toSiteVO(site));
        }
        return result;
    }

    @Override
    public SiteVO getSite(Long userId, Long siteId) {
        SiteDO siteDO = publishService.requireSiteOwned(userId, siteId);
        return toSiteVO(siteDO);
    }

    @Override
    public List<DeployVersionVO> listVersions(Long userId, Long siteId) {
        SiteDO siteDO = publishService.requireSiteOwned(userId, siteId);
        List<DeployVersionDO> versions = requireDeployVersionMapper().selectList(
                new LambdaQueryWrapper<DeployVersionDO>()
                        .eq(DeployVersionDO::getSiteId, siteDO.getId())
                        .orderByDesc(DeployVersionDO::getVersion));
        List<DeployVersionVO> result = new ArrayList<>(versions.size());
        for (DeployVersionDO dv : versions) {
            DeployVersionVO vo = BeanCopyUtils.copy(dv, DeployVersionVO::new);
            vo.setPreviewUrl(urlBuilder.previewUrl(siteDO.getUserId(), siteDO.getId(), dv.getVersion()));
            result.add(vo);
        }
        return result;
    }

    @Override
    public SiteVO toSiteVO(SiteDO siteDO) {
        if (siteDO == null) {
            return null;
        }
        SiteVO vo = BeanCopyUtils.copy(siteDO, SiteVO::new);
        if (siteDO.getPreviewVersion() != null) {
            vo.setPreviewUrl(urlBuilder.previewUrl(siteDO.getUserId(), siteDO.getId(), siteDO.getPreviewVersion()));
        }
        if (siteDO.getCurrentVersion() != null) {
            vo.setPublishUrl(urlBuilder.publishUrl(siteDO.getUserId(), siteDO.getId()));
        }
        return vo;
    }

    private SiteMapper requireSiteMapper() {
        if (siteMapper == null) {
            throw new IllegalStateException("SiteMapper 不可用");
        }
        return siteMapper;
    }

    private DeployVersionMapper requireDeployVersionMapper() {
        if (deployVersionMapper == null) {
            throw new IllegalStateException("DeployVersionMapper 不可用");
        }
        return deployVersionMapper;
    }
}
