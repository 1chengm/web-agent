package com.mcc.webagent.site;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 跨操作系统站点线上版本 {@code current} 切换策略接口。
 * Linux 环境采用原子 {@code symlink + rename(2)}，Windows 本地开发采用临时目录拷贝替换。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public interface SiteLinkStrategy {

    /**
     * 将站点目录的 {@code current} 指针切换到目标版本 {@code v{targetVersion}}。
     *
     * @param siteDir       站点根目录
     * @param targetVersion 目标版本号
     * @throws IOException 切换失败时抛出
     */
    void switchCurrent(Path siteDir, int targetVersion) throws IOException;

    /**
     * 解析当前生效的 {@code current} 目录路径。
     *
     * @param siteDir 站点根目录
     * @return 若存在则返回对应路径
     */
    Optional<Path> resolveCurrent(Path siteDir);
}
