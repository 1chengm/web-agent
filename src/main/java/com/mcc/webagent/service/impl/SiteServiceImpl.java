package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.mcc.webagent.common.constant.SiteConstant;
import com.mcc.webagent.common.enums.SandboxProfileEnum;
import com.mcc.webagent.common.enums.SiteStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.common.util.SitePathUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.DeployVersionMapper;
import com.mcc.webagent.mapper.SiteMapper;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.po.DeployVersionPO;
import com.mcc.webagent.model.po.SitePO;
import com.mcc.webagent.model.vo.DeployVersionVO;
import com.mcc.webagent.model.vo.SiteVO;
import com.mcc.webagent.service.SiteService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * {@link SiteService} 默认实现，负责站点元数据读写与版本列表查询。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
public class SiteServiceImpl implements SiteService {

    private final SiteMapper siteMapper;
    private final DeployVersionMapper deployVersionMapper;
    private final WebAgentProperties properties;

    @Override
    public SiteDTO createForConversation(Long userId, Long conversationId, String title) {
        OffsetDateTime now = OffsetDateTime.now();
        SitePO sitePO = new SitePO();
        sitePO.setUserId(userId);
        sitePO.setConversationId(conversationId);
        sitePO.setTitle(title != null && !title.isBlank() ? title : SiteConstant.DEFAULT_SITE_TITLE);
        sitePO.setStatus(SiteStatusEnum.EMPTY.getCode());
        sitePO.setCreatedAt(now);
        sitePO.setUpdatedAt(now);
        siteMapper.insert(sitePO);

        sitePO.setWorkspaceRef(conversationId != null
                ? SandboxProfileEnum.TASK.deriveSessionId(conversationId)
                : SandboxProfileEnum.TASK.deriveSessionId(sitePO.getId()));
        siteMapper.updateById(sitePO);
        return BeanCopyUtils.copy(sitePO, SiteDTO::new);
    }

    @Override
    public SiteDTO findByConversationId(Long conversationId) {
        if (conversationId == null) {
            return null;
        }
        SitePO sitePO = siteMapper.selectOne(
                new LambdaQueryWrapper<SitePO>().eq(SitePO::getConversationId, conversationId));
        return BeanCopyUtils.copy(sitePO, SiteDTO::new);
    }

    @Override
    public List<SiteVO> listSites(Long userId) {
        List<SitePO> sites = siteMapper.selectList(
                new LambdaQueryWrapper<SitePO>()
                        .eq(SitePO::getUserId, userId)
                        .orderByDesc(SitePO::getUpdatedAt)
                        .orderByDesc(SitePO::getId));
        List<SiteVO> result = new ArrayList<>(sites.size());
        for (SitePO site : sites) {
            result.add(toSiteVOFromPO(site));
        }
        return result;
    }

    @Override
    public SiteVO getSite(Long userId, Long siteId) {
        SitePO sitePO = findOwnedSite(userId, siteId);
        return toSiteVOFromPO(sitePO);
    }

    @Override
    public List<DeployVersionVO> listVersions(Long userId, Long siteId) {
        SitePO sitePO = findOwnedSite(userId, siteId);
        List<DeployVersionPO> versions = deployVersionMapper.selectList(
                new LambdaQueryWrapper<DeployVersionPO>()
                        .eq(DeployVersionPO::getSiteId, sitePO.getId())
                        .orderByDesc(DeployVersionPO::getVersion));
        WebAgentProperties.Site siteProps = properties != null ? properties.getSite() : null;
        List<DeployVersionVO> result = new ArrayList<>(versions.size());
        for (DeployVersionPO dv : versions) {
            DeployVersionVO vo = BeanCopyUtils.copy(dv, DeployVersionVO::new);
            vo.setPreviewUrl(SitePathUtils.previewUrl(siteProps, sitePO.getUserId(), sitePO.getId(), dv.getVersion()));
            result.add(vo);
        }
        return result;
    }

    @Override
    public SiteVO toSiteVO(SiteDTO siteDTO) {
        if (siteDTO == null) {
            return null;
        }
        return buildSiteVO(
                BeanCopyUtils.copy(siteDTO, SiteVO::new),
                siteDTO.getUserId(),
                siteDTO.getId(),
                siteDTO.getPreviewVersion(),
                siteDTO.getCurrentVersion());
    }

    private SitePO findOwnedSite(Long userId, Long siteId) {
        SitePO sitePO = siteMapper.selectById(siteId);
        if (sitePO == null) {
            throw BusinessException.notFound("站点不存在：" + siteId);
        }
        if (!Objects.equals(userId, sitePO.getUserId())) {
            throw BusinessException.forbidden("无权访问站点：" + siteId);
        }
        return sitePO;
    }

    private SiteVO toSiteVOFromPO(SitePO sitePO) {
        if (sitePO == null) {
            return null;
        }
        return buildSiteVO(
                BeanCopyUtils.copy(sitePO, SiteVO::new),
                sitePO.getUserId(),
                sitePO.getId(),
                sitePO.getPreviewVersion(),
                sitePO.getCurrentVersion());
    }

    private SiteVO buildSiteVO(
            SiteVO vo, Long userId, Long siteId, Integer previewVersion, Integer currentVersion) {
        WebAgentProperties.Site siteProps = properties != null ? properties.getSite() : null;
        if (previewVersion != null) {
            vo.setPreviewUrl(SitePathUtils.previewUrl(siteProps, userId, siteId, previewVersion));
        }
        if (currentVersion != null) {
            vo.setPublishUrl(SitePathUtils.publishUrl(siteProps, userId, siteId));
        }
        return vo;
    }
}
