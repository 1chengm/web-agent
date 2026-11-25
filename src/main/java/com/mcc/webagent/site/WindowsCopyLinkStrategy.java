package com.mcc.webagent.site;

import com.mcc.webagent.common.constant.SiteConsts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Windows 本地开发环境站点切换策略。
 * 通过临时目录镜像拷贝替换 {@code current}，避免 Windows 非管理员模式下创建软链受限。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public class WindowsCopyLinkStrategy implements SiteLinkStrategy {

    /**
     * 记录当前版本号的元数据文件名。
     */
    private static final String CURRENT_VERSION_MARKER = ".current-version";

    @Override
    public void switchCurrent(Path siteDir, int targetVersion) throws IOException {
        Path versionDir = siteDir.resolve(SiteConsts.VERSION_PREFIX + targetVersion);
        if (!Files.isDirectory(versionDir)) {
            throw new IOException("目标版本目录不存在: " + versionDir);
        }

        Path tmpDir = siteDir.resolve(SiteConsts.CURRENT_LINK_NAME + ".tmp-" + UUID.randomUUID());
        Path oldDir = siteDir.resolve(SiteConsts.CURRENT_LINK_NAME + ".old-" + UUID.randomUUID());
        Path currentDir = siteDir.resolve(SiteConsts.CURRENT_LINK_NAME);

        copyDirectory(versionDir, tmpDir);

        boolean movedOld = false;
        try {
            if (Files.exists(currentDir)) {
                Files.move(currentDir, oldDir, StandardCopyOption.REPLACE_EXISTING);
                movedOld = true;
            }
            Files.move(tmpDir, currentDir, StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(
                    siteDir.resolve(CURRENT_VERSION_MARKER), String.valueOf(targetVersion), StandardCharsets.UTF_8);
        } catch (IOException e) {
            // 若切换失败则尽力恢复旧版本目录
            if (movedOld && !Files.exists(currentDir) && Files.exists(oldDir)) {
                try {
                    Files.move(oldDir, currentDir, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {
                    // 忽略回滚清理异常
                }
            }
            ArchiveExtractor.deleteRecursively(tmpDir);
            throw e;
        } finally {
            if (Files.exists(oldDir)) {
                ArchiveExtractor.deleteRecursively(oldDir);
            }
        }
    }

    @Override
    public Optional<Path> resolveCurrent(Path siteDir) {
        Path current = siteDir.resolve(SiteConsts.CURRENT_LINK_NAME);
        if (Files.isDirectory(current)) {
            return Optional.of(current);
        }
        return Optional.empty();
    }

    /**
     * 递归复制目录树到目标路径。
     */
    private static void copyDirectory(Path src, Path dst) throws IOException {
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path sourcePath : walk.toList()) {
                Path relative = src.relativize(sourcePath);
                Path targetPath = dst.resolve(relative);
                if (Files.isDirectory(sourcePath)) {
                    Files.createDirectories(targetPath);
                } else if (Files.isRegularFile(sourcePath)) {
                    Path parent = targetPath.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    Files.copy(sourcePath, targetPath, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}
