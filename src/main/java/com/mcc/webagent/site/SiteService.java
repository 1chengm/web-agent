package com.mcc.webagent.site;

import com.mcc.webagent.site.entity.SiteDO;
import com.mcc.webagent.site.vo.DeployVersionVO;
import com.mcc.webagent.site.vo.SiteVO;

import java.util.List;

/**
 * 站点元数据与版本历史查询服务接口。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface SiteService {

    /**
     * 为新建的 {@code web_app} 会话创建并绑定唯一站点记录。
     *
     * @param userId         用户 ID
     * @param conversationId 会话 ID
     * @param title          初始站点标题
     * @return 新建站点实体
     */
    SiteDO createForConversation(Long userId, Long conversationId, String title);

    /**
     * 按会话 ID 查询绑定的站点记录。
     *
     * @param conversationId 会话 ID
     * @return 站点实体，不存在时返回 {@code null}
     */
    SiteDO findByConversationId(Long conversationId);

    /**
     * 查询当前用户下的所有站点列表。
     *
     * @param userId 用户 ID
     * @return 站点视图列表
     */
    List<SiteVO> listSites(Long userId);

    /**
     * 获取指定站点详情并校验归属权。
     *
     * @param userId 用户 ID
     * @param siteId 站点 ID
     * @return 站点视图
     */
    SiteVO getSite(Long userId, Long siteId);

    /**
     * 查询指定站点的全部部署版本历史（按版本号倒序）。
     *
     * @param userId 用户 ID
     * @param siteId 站点 ID
     * @return 部署版本视图列表
     */
    List<DeployVersionVO> listVersions(Long userId, Long siteId);

    /**
     * 将站点 DO 通过属性拷贝转换为 {@link SiteVO} 并补齐预览与发布 URL。
     *
     * @param siteDO 站点实体
     * @return 站点视图，入参为 null 时返回 {@code null}
     */
    SiteVO toSiteVO(SiteDO siteDO);
}
