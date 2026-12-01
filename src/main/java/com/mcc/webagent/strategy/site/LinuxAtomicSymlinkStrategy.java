package com.mcc.webagent.strategy.site;

import com.mcc.webagent.common.constant.SiteConstant;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.UUID;

/**
 * Linux 生产环境站点切换策略。
 * 创建临时相对软链 {@code current.tmp -> v{k}} 后通过原子 {@code rename(2)} 替换 {@code current}，
 * 并支持直接通过软链目标目录名零数据库查询解析当前线上版本号。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public class LinuxAtomicSymlinkStrategy implements SiteLinkStrategy {

    @Override
    public void switchCurrent(Path siteDir, int targetVersion) throws IOException {
        String versionDirName = SiteConstant.VERSION_PREFIX + targetVersion;
        Path versionDir = siteDir.resolve(versionDirName);
        if (!Files.isDirectory(versionDir)) {
            throw new IOException("目标版本目录不存在: " + versionDir);
        }

        Path tmpLink = siteDir.resolve(SiteConstant.CURRENT_LINK_NAME + ".tmp-" + UUID.randomUUID());
        Path currentLink = siteDir.resolve(SiteConstant.CURRENT_LINK_NAME);
        Path relativeTarget = Path.of(versionDirName);

        Files.createSymbolicLink(tmpLink, relativeTarget);
        try {
            Files.move(tmpLink, currentLink, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.deleteIfExists(tmpLink);
            throw e;
        }
    }

    @Override
    public Optional<Integer> resolveCurrentVersion(Path currentPath) {
        if (currentPath == null || !Files.isSymbolicLink(currentPath)) {
            return Optional.empty();
        }
        try {
            Path linkTarget = Files.readSymbolicLink(currentPath);
            Path fileName = linkTarget.getFileName();
            if (fileName == null) {
                return Optional.empty();
            }
            String name = fileName.toString();
            if (!name.startsWith(SiteConstant.VERSION_PREFIX)) {
                return Optional.empty();
            }
            int version = Integer.parseInt(name.substring(SiteConstant.VERSION_PREFIX.length()));
            return version > 0 ? Optional.of(version) : Optional.empty();
        } catch (IOException | NumberFormatException e) {
            return Optional.empty();
        }
    }
}
