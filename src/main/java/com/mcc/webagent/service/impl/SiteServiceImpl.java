package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.mcc.webagent.common.constant.SiteConstant;
import com.mcc.webagent.common.enums.SandboxProfileEnum;
import com.mcc.webagent.common.enums.SiteStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.SitePathUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.DeployVersionMapper;
import com.mcc.webagent.mapper.SiteMapper;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.SiteAccessParam;
import com.mcc.webagent.model.po.DeployVersionPO;
import com.mcc.webagent.model.po.SitePO;
import com.mcc.webagent.model.vo.DeployVersionVO;
import com.mcc.webagent.model.vo.SiteVO;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.strategy.site.SiteLinkStrategy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link SiteService} 默认实现：负责站点元数据查询、版本历史列表及静态站点访问鉴权流水线。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
public class SiteServiceImpl implements SiteService {

    private final SiteMapper siteMapper;
    private final DeployVersionMapper deployVersionMapper;
    private final SiteLinkStrategy siteLinkStrategy;
    private final JwtUtils jwtUtils;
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

    /**
     * 静态站点访问鉴权 3 步流水线：
     * <ol>
     *   <li>URI 解析与防穿越清洗（非法路径或 {@code -src} 源码目录直接拒绝）；</li>
     *   <li>已发布公开站点放行（Linux 优先通过软链零 DB 校验版本，Windows 回退查库）；</li>
     *   <li>未发布草稿校验无状态 JWT Cookie 归属人。</li>
     * </ol>
     */
    @Override
    public boolean authorizeSiteAccess(SiteAccessParam param) {
        if (param == null) {
            return false;
        }
        Optional<SitePathUtils.SiteAccessTarget> targetOpt = SitePathUtils.parseAccessTarget(param.getOriginalUri());
        if (targetOpt.isEmpty()) {
            return false;
        }
        SitePathUtils.SiteAccessTarget target = targetOpt.get();
        if (isPubliclyPublishedTarget(target)) {
            return true;
        }
        return jwtUtils.parseUserId(param.getCookieToken())
                .map(uid -> Objects.equals(target.userId(), uid))
                .orElse(false);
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

    private boolean isPubliclyPublishedTarget(SitePathUtils.SiteAccessTarget target) {
        if (properties == null || properties.getSite() == null) {
            return false;
        }
        Path currentPath = SitePathUtils.siteDir(properties.getSite(), target.userId(), target.siteId())
                .resolve(SiteConstant.CURRENT_LINK_NAME);
        if (!Files.isDirectory(currentPath)) {
            return false;
        }
        if (target.live()) {
            return true;
        }
        Optional<Integer> linkedVersion = siteLinkStrategy.resolveCurrentVersion(currentPath);
        if (linkedVersion.isPresent()) {
            return Objects.equals(linkedVersion.get(), target.version());
        }
        SitePO sitePO = siteMapper.selectById(target.siteId());
        return sitePO != null
                && Objects.equals(sitePO.getUserId(), target.userId())
                && Objects.equals(sitePO.getCurrentVersion(), target.version());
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
