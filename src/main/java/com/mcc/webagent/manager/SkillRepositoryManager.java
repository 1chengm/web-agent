package com.mcc.webagent.manager;

import com.mcc.webagent.agent.skill.EnabledSkillRepositoryDecorator;
import com.mcc.webagent.agent.skill.LazyPostgresSkillRepository;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArtifactFileUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.SkillDTO;
import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.util.SkillFileSystemHelper;
import io.agentscope.harness.agent.skill.curator.SkillSecurityScanner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.Git;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 平台 Skill 仓库管理层：集中封装 PostgreSQL 读写、已启用目录 TTL 缓存、
 * 公开 HTTPS Git/网站链接智能浅克隆拉取与 {@link SkillSecurityScanner} 静态安全扫描。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SkillRepositoryManager {

    private static final Set<String> ALLOWED_GIT_HOSTS = Set.of(
            "github.com",
            "gitee.com",
            "cnb.cool",
            "raw.githubusercontent.com",
            "skills.sh");

    private static final Set<String> IGNORED_SCAN_DIRS = Set.of(
            ".git", "node_modules", "dist", "build", "target", ".venv", "__pycache__");

    private static final int MAX_SKILL_SCAN_DEPTH = 6;

    private final LazyPostgresSkillRepository skillRepository;
    private final WebAgentProperties properties;

    private volatile CachedEnabledSkills enabledCache;

    private record CachedEnabledSkills(List<AgentSkill> skills, long expiresAtMs) {
    }

    record ResolvedGitTarget(String cloneUrl, String branch, String subPath) {
    }

    public List<AgentSkill> listAllSkills() {
        List<AgentSkill> skills = skillRepository.getAllSkills();
        return skills != null ? skills : List.of();
    }

    /**
     * 查询当前全部已启用 Skill（按名称排序，带 TTL 内存缓存，写操作自动失效）。
     */
    public List<AgentSkill> listEnabledSkills() {
        long now = System.currentTimeMillis();
        CachedEnabledSkills snap = this.enabledCache;
        if (snap != null && snap.expiresAtMs() > now) {
            return snap.skills();
        }
        synchronized (this) {
            snap = this.enabledCache;
            if (snap != null && snap.expiresAtMs() > now) {
                return snap.skills();
            }
            List<AgentSkill> enabled = listAllSkills().stream()
                    .filter(s -> s != null && s.getName() != null && !s.getName().isBlank())
                    .filter(EnabledSkillRepositoryDecorator::isEnabled)
                    .sorted(Comparator.comparing(s -> s.getName().trim()))
                    .toList();
            long ttlSec = Math.max(1L, properties.getSkill().getRouterSummaryTtlSeconds());
            this.enabledCache = new CachedEnabledSkills(enabled, now + ttlSec * 1000L);
            return enabled;
        }
    }

    public AgentSkill findSkill(String name) {
        if (name == null || name.isBlank() || !skillRepository.skillExists(name)) {
            return null;
        }
        try {
            return skillRepository.getSkill(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public boolean saveSkills(List<AgentSkill> skills, boolean overwrite) {
        if (skills == null || skills.isEmpty()) {
            return false;
        }
        boolean saved = skillRepository.save(skills, overwrite);
        this.enabledCache = null;
        return saved;
    }

    public boolean deleteSkill(String name) {
        boolean deleted = skillRepository.delete(name);
        if (deleted) {
            this.enabledCache = null;
        }
        return deleted;
    }

    public SkillSecurityScanner.ScanResult scanSkill(AgentSkill skill) {
        return SkillSecurityScanner.scan(
                skill.getName(),
                skill.getSkillContent() != null ? skill.getSkillContent() : "",
                skill.getResources() != null ? skill.getResources() : Map.of());
    }

    /**
     * 智能浅克隆拉取公开 HTTPS Git 仓库或网页链接（支持 GitHub/Gitee/CNB 的 {@code /tree/}、{@code /blob/.../SKILL.md}、
     * {@code raw.githubusercontent.com} 及 {@code skills.sh}），自动兼容空路径、父目录、单 Skill 目录与 {@code SKILL.md} 文件路径。
     */
    public List<AgentSkill> fetchSkillsFromGit(SkillDTO param) {
        ResolvedGitTarget target = resolveGitTarget(param);
        Path tempDir = resolveGitCacheRoot().resolve("import-" + UUID.randomUUID());
        try {
            Files.createDirectories(tempDir);
            CloneCommand clone = Git.cloneRepository()
                    .setURI(target.cloneUrl())
                    .setDirectory(tempDir.toFile())
                    .setDepth(1)
                    .setCloneAllBranches(false);
            if (target.branch() != null) {
                clone.setBranch(target.branch())
                        .setBranchesToClone(List.of("refs/heads/" + target.branch()));
            }
            try (Git ignored = clone.call()) {
                log.info("浅克隆 Skill 仓库成功：url={}, branch={}, subPath={}",
                        target.cloneUrl(), target.branch(), target.subPath());
            }
            return discoverSkillsInDirectory(tempDir, target.subPath(), target.cloneUrl());
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            log.warn("从 Git 仓库拉取 Skill 失败：url={}, branch={}, error={}",
                    target.cloneUrl(), target.branch(), e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "拉取 Git 仓库失败：" + e.getMessage(), e);
        } finally {
            ArtifactFileUtils.deleteDirectoryQuietly(tempDir);
        }
    }

    /**
     * 统一解析并校验用户输入的仓库地址或网页链接，兼容直接粘贴 GitHub/Gitee/CNB 目录/文件链接与 skills.sh 链接。
     */
    static ResolvedGitTarget resolveGitTarget(SkillDTO param) {
        if (param == null || param.getRepoUrl() == null || param.getRepoUrl().isBlank()) {
            throw BusinessException.badRequest("Git 仓库或技能链接不能为空");
        }
        String trimmed = param.getRepoUrl().trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw BusinessException.badRequest("仓库链接格式无效：" + trimmed);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw BusinessException.badRequest("仅允许使用 HTTPS 协议的公开仓库或技能链接");
        }
        if (uri.getUserInfo() != null && !uri.getUserInfo().isBlank()) {
            throw BusinessException.badRequest("禁止在仓库 URL 中嵌入账号或密钥");
        }
        String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.ROOT) : "";
        if (!ALLOWED_GIT_HOSTS.contains(host)) {
            throw BusinessException.badRequest(
                    "仅支持受控公开平台（github.com / gitee.com / cnb.cool / skills.sh）：" + host);
        }
        String rawPath = uri.getPath() != null ? uri.getPath() : "";
        if (rawPath.length() < 3 || rawPath.contains("..")) {
            throw BusinessException.badRequest("仓库路径不合法");
        }

        String[] segments = rawPath.replaceAll("^/+|/+$", "").split("/");
        String cloneUrl = trimmed;
        String urlBranch = null;
        String urlSubPath = null;

        if ("skills.sh".equals(host)) {
            if (segments.length < 2) {
                throw BusinessException.badRequest("skills.sh 链接格式应为 https://skills.sh/<owner>/<repo>[/<skill>]");
            }
            cloneUrl = "https://github.com/" + segments[0] + "/" + segments[1] + ".git";
            if (segments.length >= 3) {
                urlSubPath = String.join("/", java.util.Arrays.copyOfRange(segments, 2, segments.length));
            }
        } else if ("raw.githubusercontent.com".equals(host)) {
            if (segments.length < 4) {
                throw BusinessException.badRequest("raw.githubusercontent.com 链接格式不完整");
            }
            cloneUrl = "https://github.com/" + segments[0] + "/" + segments[1] + ".git";
            urlBranch = segments[2];
            urlSubPath = String.join("/", java.util.Arrays.copyOfRange(segments, 3, segments.length));
        } else {
            // 兼容 github.com/{owner}/{repo}/tree|blob/{branch}/{subPath...}
            // 以及 cnb.cool/{group...}/{repo}/-/tree|blob/{branch}/{subPath...}
            int markerIdx = -1;
            int repoEndIdx = -1;
            for (int i = 2; i < segments.length; i++) {
                if ("-".equals(segments[i]) && i + 1 < segments.length
                        && ("tree".equals(segments[i + 1]) || "blob".equals(segments[i + 1]))) {
                    repoEndIdx = i;
                    markerIdx = i + 1;
                    break;
                }
                if ("tree".equals(segments[i]) || "blob".equals(segments[i])) {
                    repoEndIdx = i;
                    markerIdx = i;
                    break;
                }
            }
            if (markerIdx > 0 && markerIdx + 1 < segments.length) {
                String repoBase = String.join("/", java.util.Arrays.copyOfRange(segments, 0, repoEndIdx));
                cloneUrl = "https://" + host + "/" + repoBase + (repoBase.endsWith(".git") ? "" : ".git");
                urlBranch = segments[markerIdx + 1];
                if (markerIdx + 2 < segments.length) {
                    urlSubPath = String.join("/", java.util.Arrays.copyOfRange(segments, markerIdx + 2, segments.length));
                }
            } else {
                String cleanBase = String.join("/", segments);
                cloneUrl = "https://" + host + "/" + cleanBase + (cleanBase.endsWith(".git") ? "" : ".git");
            }
        }

        String explicitBranch = (param.getBranch() != null && !param.getBranch().isBlank())
                ? param.getBranch().trim()
                : null;
        String finalBranch = explicitBranch != null ? explicitBranch : urlBranch;

        String rawSub = (param.getSubPath() != null && !param.getSubPath().isBlank())
                ? param.getSubPath().trim()
                : urlSubPath;
        String finalSubPath = normalizeSubPath(rawSub);
        return new ResolvedGitTarget(cloneUrl, finalBranch, finalSubPath);
    }

    private static String normalizeSubPath(String rawSub) {
        if (rawSub == null || rawSub.isBlank()) {
            return null;
        }
        String normalized = rawSub.trim().replace('\\', '/');
        if (normalized.contains("..")) {
            throw BusinessException.badRequest("subPath 不能包含路径穿越片段");
        }
        normalized = normalized.replaceAll("^/+|/+$", "");
        if (normalized.equalsIgnoreCase("SKILL.md")) {
            return null;
        }
        if (normalized.toLowerCase(Locale.ROOT).endsWith("/skill.md")) {
            normalized = normalized.substring(0, normalized.length() - "/skill.md".length());
        }
        return normalized.isBlank() ? null : normalized;
    }

    static List<AgentSkill> discoverSkillsInDirectory(Path repoRoot, String subPath, String source) throws IOException {
        Path searchRoot = repoRoot;
        if (subPath != null) {
            Path direct = repoRoot.resolve(subPath).normalize();
            Path underSkills = repoRoot.resolve("skills").resolve(subPath).normalize();
            if (direct.startsWith(repoRoot) && Files.isDirectory(direct)) {
                searchRoot = direct;
            } else if (underSkills.startsWith(repoRoot) && Files.isDirectory(underSkills)) {
                searchRoot = underSkills;
            } else {
                throw BusinessException.badRequest("仓库中未找到指定子目录：" + subPath);
            }
        }

        List<Path> skillDirs = new ArrayList<>();
        if (SkillFileSystemHelper.hasSkillFile(searchRoot)) {
            skillDirs.add(searchRoot);
        } else {
            Path finalRoot = searchRoot;
            Files.walkFileTree(searchRoot, Set.of(), MAX_SKILL_SCAN_DEPTH, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(finalRoot)) {
                        String dirName = dir.getFileName() != null ? dir.getFileName().toString() : "";
                        if (IGNORED_SCAN_DIRS.contains(dirName)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        if (SkillFileSystemHelper.hasSkillFile(dir)) {
                            skillDirs.add(dir);
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }

        skillDirs.sort(Comparator.comparing(Path::toString));
        List<AgentSkill> skills = new ArrayList<>(skillDirs.size());
        for (Path dir : skillDirs) {
            try {
                AgentSkill loaded = SkillFileSystemHelper.loadSkillFromDirectory(dir, source);
                if (loaded != null) {
                    skills.add(loaded);
                }
            } catch (Exception e) {
                log.warn("解析目录 Skill 失败（已跳过）：dir={}, error={}", dir, e.getMessage());
            }
        }
        return skills;
    }

    private Path resolveGitCacheRoot() {
        String configured = properties.getSkill().getGitCacheRootDir();
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured.trim());
        }
        return Path.of(System.getProperty("java.io.tmpdir"), "web-agent-skill-git");
    }
}
