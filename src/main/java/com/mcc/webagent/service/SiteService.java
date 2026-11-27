package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.SiteAccessParam;
import com.mcc.webagent.model.vo.DeployVersionVO;
import com.mcc.webagent.model.vo.SiteVO;

import java.util.List;

/**
 * 站点元数据、版本历史查询与静态资源访问鉴权服务接口。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface SiteService {

    SiteDTO createForConversation(Long userId, Long conversationId, String title);

    SiteDTO findByConversationId(Long conversationId);

    boolean authorizeSiteAccess(SiteAccessParam param);

    List<SiteVO> listSites(Long userId);

    SiteVO getSite(Long userId, Long siteId);

    List<DeployVersionVO> listVersions(Long userId, Long siteId);

    SiteVO toSiteVO(SiteDTO siteDTO);
}
