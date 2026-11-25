package com.mcc.webagent.site;

import com.mcc.webagent.site.entity.DeployVersionDO;
import com.mcc.webagent.site.entity.SiteDO;
import com.mcc.webagent.site.vo.PublishResultVO;

import java.nio.file.Path;

/**
 * 纯 Java 两阶段静态站点发布服务接口（严禁暴露给 LLM 工具面）。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface PublishService {

    /**
     * 不可变预览版本落盘结果。
     *
     * @param siteId        站点 ID
     * @param version       递增版本号
     * @param artifactId    dist 产物 ID
     * @param srcArtifactId 源码归档产物 ID
     * @param title         站点标题
     * @param previewUrl    不可变预览路径
     * @param contentHash   内容 SHA-256 哈希
     * @param fileCount     文件数
     * @param sizeBytes     产物总字节数
     */
    record StagePreviewResult(
            Long siteId,
            int version,
            Long artifactId,
            Long srcArtifactId,
            String title,
            String previewUrl,
            String contentHash,
            int fileCount,
            long sizeBytes) {
    }

    /**
     * 阶段 1：校验产物、上传 MinIO、解包不可变 {@code v{n}/} 与 {@code v{n}-src/} 并落库预览记录。
     *
     * @param userId         所属用户 ID
     * @param siteId         站点 ID
     * @param conversationId 会话 ID
     * @param turnId         轮次 ID
     * @param title          可选标题
     * @param distTarGz      dist.tar.gz 字节
     * @param srcTarGz       src.tar.gz 字节
     * @return 预览落盘结果
     */
    StagePreviewResult stagePreview(
            Long userId,
            Long siteId,
            Long conversationId,
            Long turnId,
            String title,
            byte[] distTarGz,
            byte[] srcTarGz);

    /**
     * 阶段 2：将指定版本（缺省取最新预览版）原子切换为 {@code current} 正式上线。
     *
     * @param userId           当前用户 ID
     * @param siteId           站点 ID
     * @param requestedVersion 指定版本号（为空则取最新预览版）
     * @return 发布结果 VO
     */
    PublishResultVO publish(Long userId, Long siteId, Integer requestedVersion);

    /**
     * 回滚正式站 {@code current} 至指定历史版本，原 {@code ACTIVE} 版本标记为 {@code ROLLED_BACK}。
     *
     * @param userId        当前用户 ID
     * @param siteId        站点 ID
     * @param targetVersion 目标回滚版本号
     * @return 回滚结果 VO
     */
    PublishResultVO rollback(Long userId, Long siteId, Integer targetVersion);

    /**
     * 确保目标版本的本地磁盘目录存在，若热缓存已被回收则从 MinIO 懒回补解包。
     *
     * @param userId   用户 ID
     * @param siteId   站点 ID
     * @param dv       版本实体
     * @param isSource true 表示源码目录，false 表示产物目录
     * @return 本地可用目录路径
     */
    Path ensureLocalVersionDir(Long userId, Long siteId, DeployVersionDO dv, boolean isSource);

    /**
     * 校验站点存在且归属当前用户。
     *
     * @param userId 当前用户 ID
     * @param siteId 站点 ID
     * @return 站点实体
     */
    SiteDO requireSiteOwned(Long userId, Long siteId);

    /**
     * 按站点 ID 与版本号查询版本记录。
     *
     * @param siteId  站点 ID
     * @param version 版本号
     * @return 版本记录，不存在时返回 {@code null}
     */
    DeployVersionDO findDeployVersion(Long siteId, int version);
}
