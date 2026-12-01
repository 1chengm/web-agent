package com.mcc.webagent.strategy.site;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 跨操作系统站点线上版本 {@code current} 切换与版本解析策略接口。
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
     * 解析 {@code current} 指向的当前已发布版本号（Linux 软链零 DB 读取，Windows 返回空交由业务层回退查库）。
     *
     * @param currentPath 站点 {@code current} 路径
     * @return 解析出的正整数版本号；非软链或不支持直接解析时返回 {@link Optional#empty()}
     */
    Optional<Integer> resolveCurrentVersion(Path currentPath);
}
