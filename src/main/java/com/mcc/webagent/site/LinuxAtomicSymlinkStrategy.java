package com.mcc.webagent.site;

import com.mcc.webagent.common.constant.SiteConsts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.UUID;

/**
 * Linux 生产环境站点切换策略。
 * 创建临时相对软链 {@code current.tmp -> v{k}} 后通过原子 {@code rename(2)} 替换 {@code current}。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public class LinuxAtomicSymlinkStrategy implements SiteLinkStrategy {

    @Override
    public void switchCurrent(Path siteDir, int targetVersion) throws IOException {
        String versionDirName = SiteConsts.VERSION_PREFIX + targetVersion;
        Path versionDir = siteDir.resolve(versionDirName);
        if (!Files.isDirectory(versionDir)) {
            throw new IOException("目标版本目录不存在: " + versionDir);
        }

        Path tmpLink = siteDir.resolve(SiteConsts.CURRENT_LINK_NAME + ".tmp-" + UUID.randomUUID());
        Path currentLink = siteDir.resolve(SiteConsts.CURRENT_LINK_NAME);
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
    public Optional<Path> resolveCurrent(Path siteDir) {
        Path current = siteDir.resolve(SiteConsts.CURRENT_LINK_NAME);
        if (Files.exists(current)) {
            return Optional.of(current);
        }
        return Optional.empty();
    }
}
