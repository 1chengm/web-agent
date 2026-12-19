package com.mcc.webagent.manager;

import com.mcc.webagent.agent.skill.EnabledSkillRepositoryDecorator;
import com.mcc.webagent.agent.skill.LazyPostgresSkillRepository;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArtifactFileUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.SkillDTO;
import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.GitSkillRepository;
import io.agentscope.harness.agent.skill.curator.SkillSecurityScanner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 平台 Skill 仓库管理层：集中封装 PostgreSQL 读写、已启用目录 TTL 缓存、
 * 公开 HTTPS Git 仓库受控拉取与 {@link SkillSecurityScanner} 静态安全扫描。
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
            "cnb.cool");

    private final LazyPostgresSkillRepository skillRepository;
    private final WebAgentProperties properties;

    private volatile CachedEnabledSkills enabledCache;

    private record CachedEnabledSkills(List<AgentSkill> skills, long expiresAtMs) {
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
     * 临时拉取指定公开 HTTPS Git 仓库并解析全部 {@link AgentSkill}，拉取完毕立即清理临时目录。
     */
    public List<AgentSkill> fetchSkillsFromGit(SkillDTO param) {
        if (param == null) {
            throw BusinessException.badRequest("Git 导入参数不能为空");
        }
        String repoUrl = validateAndNormalizeGitUrl(param.getRepoUrl());
        String branch = (param.getBranch() != null && !param.getBranch().isBlank())
                ? param.getBranch().trim()
                : "main";
        String subPath = (param.getSubPath() != null && !param.getSubPath().isBlank())
                ? param.getSubPath().trim()
                : null;
        if (subPath != null && (subPath.startsWith("/") || subPath.contains("..") || subPath.contains("\\"))) {
            throw BusinessException.badRequest("subPath 不能包含绝对路径或路径穿越片段");
        }

        Path tempDir = resolveGitCacheRoot().resolve("import-" + UUID.randomUUID());
        try {
            Files.createDirectories(tempDir);
            try (GitSkillRepository gitRepo = subPath != null
                    ? new GitSkillRepository(repoUrl, branch, tempDir, null, false, subPath)
                    : new GitSkillRepository(repoUrl, branch, tempDir, null, false)) {
                gitRepo.sync();
                List<AgentSkill> loaded = gitRepo.getAllSkills();
                return loaded != null ? List.copyOf(loaded) : List.of();
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            log.warn("从 Git 仓库拉取 Skill 失败：repoUrl={}, branch={}, error={}", repoUrl, branch, e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "拉取 Git 仓库失败：" + e.getMessage(), e);
        } finally {
            ArtifactFileUtils.deleteDirectoryQuietly(tempDir);
        }
    }

    private static String validateAndNormalizeGitUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw BusinessException.badRequest("Git 仓库地址不能为空");
        }
        String trimmed = rawUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw BusinessException.badRequest("Git 仓库地址格式无效：" + trimmed);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw BusinessException.badRequest("仅允许使用 HTTPS 协议的公开 Git 仓库");
        }
        if (uri.getUserInfo() != null && !uri.getUserInfo().isBlank()) {
            throw BusinessException.badRequest("禁止在仓库 URL 中嵌入账号或密钥");
        }
        String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.ROOT) : "";
        if (!ALLOWED_GIT_HOSTS.contains(host)) {
            throw BusinessException.badRequest("仅支持从受控托管平台导入（github.com / gitee.com / cnb.cool）：" + host);
        }
        if (uri.getPath() == null || uri.getPath().length() < 3 || uri.getPath().contains("..")) {
            throw BusinessException.badRequest("Git 仓库路径不合法");
        }
        return trimmed;
    }

    private Path resolveGitCacheRoot() {
        String configured = properties.getSkill().getGitCacheRootDir();
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured.trim());
        }
        return Path.of(System.getProperty("java.io.tmpdir"), "web-agent-skill-git");
    }
}
