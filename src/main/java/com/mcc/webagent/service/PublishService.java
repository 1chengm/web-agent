package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.DistValidationDTO;
import com.mcc.webagent.model.dto.StagePreviewDTO;
import com.mcc.webagent.model.dto.StagePreviewResultDTO;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.param.VersionDirParam;
import com.mcc.webagent.model.vo.PublishResultVO;

import java.nio.file.Path;

/**
 * 纯 Java 两阶段静态站点发布服务接口（严禁暴露给 LLM 工具面）。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface PublishService {

    /**
     * 对打包的 {@code dist.tar.gz} 执行全量安全与路径校验。
     *
     * @param distTarGz 构建产物压缩包字节
     * @return 校验结果传输对象
     */
    DistValidationDTO validateDistArchive(byte[] distTarGz);

    /**
     * 阶段 1：校验产物、上传 MinIO、解包不可变 {@code v{n}/} 与 {@code v{n}-src/} 并落库预览记录。
     *
     * @param dto 预览落盘入参对象
     * @return 预览落盘结果传输对象
     */
    StagePreviewResultDTO stagePreview(StagePreviewDTO dto);

    /**
     * 阶段 2：将指定版本（缺省取最新预览版）原子切换为 {@code current} 正式上线。
     *
     * @param param 站点版本参数对象
     * @return 发布结果视图对象
     */
    PublishResultVO publish(SiteVersionParam param);

    /**
     * 回滚正式站 {@code current} 至指定历史版本，原 {@code ACTIVE} 版本标记为 {@code ROLLED_BACK}。
     *
     * @param param 站点版本参数对象
     * @return 回滚结果视图对象
     */
    PublishResultVO rollback(SiteVersionParam param);

    /**
     * 校验归属并确保目标版本的本地磁盘目录存在，若热缓存已被回收则从 MinIO 懒回补解包。
     *
     * @param param 版本目录参数对象
     * @return 本地可用目录路径
     */
    Path ensureLocalVersionDir(VersionDirParam param);
}
