package com.mcc.webagent.site.impl;

import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.constant.SiteConsts;
import com.mcc.webagent.site.DistValidator;
import com.mcc.webagent.site.PublishService;
import com.mcc.webagent.site.SiteCodeService;
import com.mcc.webagent.site.entity.DeployVersionDO;
import com.mcc.webagent.site.vo.FileTreeNodeVO;
import com.mcc.webagent.site.vo.SiteFileContentVO;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * {@link SiteCodeService} 默认实现：毫秒级直读不可变源码快照，绝不唤醒 Docker 容器。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
public class SiteCodeServiceImpl implements SiteCodeService {

    private final PublishService publishService;

    public SiteCodeServiceImpl(PublishService publishService) {
        this.publishService = publishService;
    }

    @Override
    public List<FileTreeNodeVO> listFiles(Long userId, Long siteId, int version) {
        if (version <= 0) {
            throw ApiException.badRequest("版本号必须为正整数");
        }
        publishService.requireSiteOwned(userId, siteId);
        DeployVersionDO dv = publishService.findDeployVersion(siteId, version);
        if (dv == null) {
            throw ApiException.notFound("版本 v" + version + " 不存在");
        }

        Path srcRoot = publishService.ensureLocalVersionDir(userId, siteId, dv, true);
        try {
            return buildTree(srcRoot, srcRoot);
        } catch (IOException e) {
            throw new IllegalStateException("读取站点源码树失败，siteId=" + siteId + ", version=" + version, e);
        }
    }

    @Override
    public SiteFileContentVO readFile(Long userId, Long siteId, int version, String rawPath) {
        if (version <= 0) {
            throw ApiException.badRequest("版本号必须为正整数");
        }
        String normalizedPath = validateAndNormalizeRelativePath(rawPath);

        publishService.requireSiteOwned(userId, siteId);
        DeployVersionDO dv = publishService.findDeployVersion(siteId, version);
        if (dv == null) {
            throw ApiException.notFound("版本 v" + version + " 不存在");
        }

        Path srcRoot = publishService.ensureLocalVersionDir(userId, siteId, dv, true);
        return readFileFromRoot(srcRoot, normalizedPath);
    }

    @Override
    public SiteFileContentVO readFileFromRoot(Path srcRoot, String rawPath) {
        String normalizedPath = validateAndNormalizeRelativePath(rawPath);
        try {
            Path canonicalRoot = srcRoot.toRealPath();
            Path target = canonicalRoot.resolve(normalizedPath).normalize();
            if (!target.startsWith(canonicalRoot)) {
                throw ApiException.forbidden("路径超出源码根目录");
            }
            if (!Files.exists(target)) {
                throw ApiException.notFound("文件不存在：" + normalizedPath);
            }
            if (Files.isSymbolicLink(target)) {
                throw ApiException.forbidden("禁止访问软链接文件");
            }
            Path realTarget = target.toRealPath();
            if (!realTarget.startsWith(canonicalRoot)) {
                throw ApiException.forbidden("解析后的真实路径超出源码根目录");
            }
            if (Files.isDirectory(realTarget)) {
                throw ApiException.badRequest("目标路径为目录，非文本文件");
            }
            if (Files.size(realTarget) > SiteConsts.MAX_CODE_READ_BYTES) {
                throw ApiException.badRequest("文件体积超过可读取上限");
            }
            String content = Files.readString(realTarget, StandardCharsets.UTF_8);
            return new SiteFileContentVO(normalizedPath, content);
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalStateException("读取源码文件失败：" + normalizedPath, e);
        }
    }

    /**
     * 递归构建目录优先、按名称排序的文件树。
     *
     * @param root       源码根目录
     * @param currentDir 当前遍历目录
     * @return 文件树节点列表
     * @throws IOException 读取目录失败时抛出
     */
    public List<FileTreeNodeVO> buildTree(Path root, Path currentDir) throws IOException {
        if (!Files.isDirectory(currentDir)) {
            return Collections.emptyList();
        }
        List<Path> children;
        try (Stream<Path> stream = Files.list(currentDir)) {
            children = stream.toList();
        }

        List<FileTreeNodeVO> dirs = new ArrayList<>(children.size());
        List<FileTreeNodeVO> files = new ArrayList<>(children.size());

        for (Path child : children) {
            if (Files.isSymbolicLink(child)) {
                continue;
            }
            String name = child.getFileName().toString();
            String relPath = root.relativize(child).toString().replace('\\', '/');
            if (DistValidator.isForbiddenDotEnv(relPath)) {
                continue;
            }
            if (Files.isDirectory(child)) {
                if (SiteConsts.EXCLUDED_SOURCE_DIRS.contains(name)) {
                    continue;
                }
                List<FileTreeNodeVO> subChildren = buildTree(root, child);
                dirs.add(new FileTreeNodeVO(name, relPath, SiteConsts.NODE_TYPE_DIRECTORY, null, subChildren));
            } else if (Files.isRegularFile(child)) {
                files.add(new FileTreeNodeVO(name, relPath, SiteConsts.NODE_TYPE_FILE, Files.size(child), null));
            }
        }

        dirs.sort(Comparator.comparing(FileTreeNodeVO::getName, String.CASE_INSENSITIVE_ORDER));
        files.sort(Comparator.comparing(FileTreeNodeVO::getName, String.CASE_INSENSITIVE_ORDER));

        List<FileTreeNodeVO> merged = new ArrayList<>(dirs.size() + files.size());
        merged.addAll(dirs);
        merged.addAll(files);
        return merged;
    }

    /**
     * 校验并规范化相对源码路径，拒绝绝对路径、空字节、反斜杠、编码穿越、{@code ..} 及敏感目录。
     *
     * @param rawPath 客户端传入的路径参数
     * @return 规范化后的安全相对路径
     */
    public static String validateAndNormalizeRelativePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw ApiException.badRequest("文件路径不能为空");
        }
        String lower = rawPath.toLowerCase(Locale.ROOT);
        if (rawPath.indexOf('\0') >= 0
                || rawPath.contains("\\")
                || rawPath.contains(":")
                || rawPath.startsWith("/")
                || lower.contains("%2e")
                || lower.contains("%2f")
                || lower.contains("%5c")
                || lower.contains("%00")) {
            throw ApiException.badRequest("非法文件路径");
        }

        String trimmed = rawPath;
        while (trimmed.startsWith("./")) {
            trimmed = trimmed.substring(2);
        }
        String[] segments = trimmed.split("/");
        List<String> clean = new ArrayList<>(segments.length);
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                throw ApiException.forbidden("禁止路径穿越访问");
            }
            clean.add(seg);
        }
        if (clean.isEmpty()) {
            throw ApiException.badRequest("文件路径为空");
        }
        if (SiteConsts.EXCLUDED_SOURCE_DIRS.contains(clean.get(0))) {
            throw ApiException.forbidden("禁止访问目录：" + clean.get(0));
        }
        String normalized = String.join("/", clean);
        if (DistValidator.isForbiddenDotEnv(normalized)) {
            throw ApiException.forbidden("禁止访问 .env 敏感文件");
        }
        return normalized;
    }
}
