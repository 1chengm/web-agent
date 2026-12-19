package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.skill.EnabledSkillRepositoryDecorator;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.SkillRepositoryManager;
import com.mcc.webagent.model.dto.SkillDTO;
import com.mcc.webagent.model.vo.SkillDetailVO;
import com.mcc.webagent.model.vo.SkillGitImportResultVO;
import com.mcc.webagent.model.vo.SkillScanFindingVO;
import com.mcc.webagent.model.vo.SkillSummaryVO;
import com.mcc.webagent.service.SkillService;
import io.agentscope.core.skill.AgentSkill;
import io.agentscope.harness.agent.skill.curator.SkillSecurityScanner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * {@link SkillService} 默认实现：执行资源路径防穿越与单文件体积限制、
 * {@link SkillSecurityScanner} 安全门禁（{@code SAFE/CAUTION} 落库留痕，{@code DANGEROUS} 硬拦截）与 Git 一步式导入。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SkillServiceImpl implements SkillService {

    private static final Pattern SKILL_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$");
    private static final String DEFAULT_SOURCE = "manual";

    private static final String META_GIT_REPO_URL = "gitRepoUrl";
    private static final String META_GIT_BRANCH = "gitBranch";
    private static final String META_GIT_SUB_PATH = "gitSubPath";
    private static final String META_SCAN_VERDICT = "scanVerdict";
    private static final String META_UPDATED_BY = "updatedBy";
    private static final String META_UPDATED_AT = "updatedAt";

    private final SkillRepositoryManager skillRepositoryManager;
    private final WebAgentProperties properties;

    @Override
    public List<SkillSummaryVO> listAllSkills() {
        return skillRepositoryManager.listAllSkills().stream()
                .map(SkillServiceImpl::toSummaryVO)
                .sorted(Comparator.comparing(SkillSummaryVO::getName))
                .toList();
    }

    @Override
    public List<SkillSummaryVO> listAvailableSkills() {
        return skillRepositoryManager.listEnabledSkills().stream()
                .map(SkillServiceImpl::toSummaryVO)
                .toList();
    }

    @Override
    public SkillDetailVO getSkillDetail(String name) {
        AgentSkill skill = requireExistingSkill(name);
        return toDetailVO(skill, skillRepositoryManager.scanSkill(skill));
    }

    @Override
    public SkillDetailVO saveSkill(SkillDTO request) {
        Long operatorUserId = UserContextUtils.requireUserId();
        String name = request.getName().trim();
        String description = request.getDescription().trim();
        String skillContent = request.getSkillContent().trim();
        Map<String, String> cleanResources = sanitizeResources(request.getResources());

        boolean overwrite = request.getOverwrite() == null || request.getOverwrite();
        AgentSkill existing = skillRepositoryManager.findSkill(name);
        if (existing != null && !overwrite) {
            throw BusinessException.conflict(ErrorCodeEnum.RESOURCE_CONFLICT, "同名 Skill 已存在：" + name);
        }

        String source = (request.getSource() != null && !request.getSource().isBlank())
                ? request.getSource().trim()
                : (existing != null && existing.getSource() != null ? existing.getSource() : DEFAULT_SOURCE);
        boolean enabled = request.getEnabled() != null
                ? request.getEnabled()
                : (existing == null || EnabledSkillRepositoryDecorator.isEnabled(existing));

        Map<String, Object> metadata = copyMetadata(existing);
        AgentSkill candidate = AgentSkill.builder()
                .metadata(metadata)
                .name(name)
                .description(description)
                .skillContent(skillContent)
                .resources(cleanResources)
                .source(source)
                .build();

        SkillSecurityScanner.ScanResult scan = skillRepositoryManager.scanSkill(candidate);
        if (scan.verdict() == SkillSecurityScanner.Verdict.DANGEROUS) {
            List<String> details = scan.findings().stream()
                    .map(f -> f.file() + ":" + f.line() + " [" + f.severity() + "] " + f.description())
                    .toList();
            throw BusinessException.of(
                    ErrorCodeEnum.INVALID_PARAM,
                    "Skill 安全扫描未通过（DANGEROUS），已拦截入库",
                    details);
        }

        applyAuditMetadata(metadata, enabled, scan.verdict().name(), operatorUserId, null);
        AgentSkill toSave = candidate.toBuilder().metadata(metadata).name(name).description(description).build();
        skillRepositoryManager.saveSkills(List.of(toSave), true);
        log.info("保存 Skill 成功：name={}, enabled={}, verdict={}, operatorUserId={}",
                name, enabled, scan.verdict(), operatorUserId);
        return toDetailVO(toSave, scan);
    }

    @Override
    public SkillSummaryVO updateSkillStatus(SkillDTO request) {
        if (request == null) {
            throw BusinessException.badRequest("Skill 请求体不能为空");
        }
        Long operatorUserId = UserContextUtils.requireUserId();
        boolean enabled = Boolean.TRUE.equals(request.getEnabled());
        AgentSkill existing = requireExistingSkill(request.getName());
        Map<String, Object> metadata = copyMetadata(existing);
        applyAuditMetadata(metadata, enabled, null, operatorUserId, null);

        AgentSkill updated = existing.toBuilder()
                .metadata(metadata)
                .name(existing.getName())
                .description(existing.getDescription())
                .build();
        skillRepositoryManager.saveSkills(List.of(updated), true);
        log.info("更新 Skill 状态：name={}, enabled={}, operatorUserId={}", existing.getName(), enabled, operatorUserId);
        return toSummaryVO(updated);
    }

    @Override
    public void deleteSkill(SkillDTO request) {
        if (request == null) {
            throw BusinessException.badRequest("Skill 请求体不能为空");
        }
        Long operatorUserId = UserContextUtils.requireUserId();
        AgentSkill existing = requireExistingSkill(request.getName());
        skillRepositoryManager.deleteSkill(existing.getName());
        log.info("删除 Skill 成功：name={}, operatorUserId={}", existing.getName(), operatorUserId);
    }

    @Override
    public SkillGitImportResultVO importFromGit(SkillDTO request) {
        if (request == null) {
            throw BusinessException.badRequest("Git 导入参数不能为空");
        }
        Long operatorUserId = UserContextUtils.requireUserId();
        String branch = (request.getBranch() != null && !request.getBranch().isBlank())
                ? request.getBranch().trim()
                : "main";
        boolean overwrite = Boolean.TRUE.equals(request.getOverwrite());

        List<AgentSkill> fetched = skillRepositoryManager.fetchSkillsFromGit(request);
        String repoUrl = request.getRepoUrl().trim();

        Set<String> existingNames = overwrite
                ? Set.of()
                : skillRepositoryManager.listAllSkills().stream()
                        .map(AgentSkill::getName)
                        .collect(Collectors.toSet());

        List<AgentSkill> toPersist = new ArrayList<>();
        List<SkillGitImportResultVO.ImportedItem> imported = new ArrayList<>();
        List<SkillGitImportResultVO.SkippedItem> skipped = new ArrayList<>();
        List<SkillGitImportResultVO.BlockedItem> blocked = new ArrayList<>();
        String nowStr = OffsetDateTime.now().toString();

        for (AgentSkill raw : fetched) {
            processGitSkill(raw, repoUrl, branch, request.getSubPath(), overwrite, existingNames,
                    operatorUserId, nowStr, toPersist, imported, skipped, blocked);
        }

        if (!toPersist.isEmpty()) {
            skillRepositoryManager.saveSkills(toPersist, overwrite);
        }
        log.info("Git 导入 Skill 完成：repoUrl={}, discovered={}, imported={}, skipped={}, blocked={}, operatorUserId={}",
                repoUrl, fetched.size(), imported.size(), skipped.size(), blocked.size(), operatorUserId);

        return SkillGitImportResultVO.builder()
                .repoUrl(repoUrl)
                .branch(branch)
                .discoveredCount(fetched.size())
                .imported(imported)
                .skipped(skipped)
                .blocked(blocked)
                .build();
    }

    private void processGitSkill(
            AgentSkill raw,
            String repoUrl,
            String branch,
            String subPath,
            boolean overwrite,
            Set<String> existingNames,
            Long operatorUserId,
            String nowStr,
            List<AgentSkill> toPersist,
            List<SkillGitImportResultVO.ImportedItem> imported,
            List<SkillGitImportResultVO.SkippedItem> skipped,
            List<SkillGitImportResultVO.BlockedItem> blocked) {
        if (raw == null || raw.getName() == null || raw.getName().isBlank()) {
            return;
        }
        String skillName = raw.getName().trim();
        if (!SKILL_NAME_PATTERN.matcher(skillName).matches()) {
            skipped.add(SkillGitImportResultVO.SkippedItem.builder().name(skillName).reason("Skill 名称格式非法").build());
            return;
        }
        if (!overwrite && existingNames.contains(skillName)) {
            skipped.add(SkillGitImportResultVO.SkippedItem.builder().name(skillName).reason("同名 Skill 已存在且未开启覆盖").build());
            return;
        }
        Map<String, String> cleanResources;
        try {
            cleanResources = sanitizeResources(raw.getResources());
        } catch (BusinessException be) {
            skipped.add(SkillGitImportResultVO.SkippedItem.builder().name(skillName).reason(be.getMessage()).build());
            return;
        }

        String source = (raw.getSource() != null && !raw.getSource().isBlank()) ? raw.getSource() : "git";
        AgentSkill sanitized = raw.toBuilder()
                .name(skillName)
                .description(raw.getDescription())
                .source(source)
                .resources(cleanResources)
                .build();

        SkillSecurityScanner.ScanResult scan = skillRepositoryManager.scanSkill(sanitized);
        if (scan.verdict() == SkillSecurityScanner.Verdict.DANGEROUS) {
            blocked.add(SkillGitImportResultVO.BlockedItem.builder()
                    .name(skillName)
                    .scanVerdict(scan.verdict().name())
                    .findings(toFindingVOs(scan))
                    .build());
            return;
        }

        Map<String, Object> metadata = copyMetadata(raw);
        metadata.put(META_GIT_REPO_URL, repoUrl);
        metadata.put(META_GIT_BRANCH, branch);
        if (subPath != null && !subPath.isBlank()) {
            metadata.put(META_GIT_SUB_PATH, subPath.trim());
        }
        applyAuditMetadata(metadata, true, scan.verdict().name(), operatorUserId, nowStr);

        toPersist.add(sanitized.toBuilder().metadata(metadata).name(skillName).description(raw.getDescription()).build());
        imported.add(SkillGitImportResultVO.ImportedItem.builder()
                .name(skillName)
                .scanVerdict(scan.verdict().name())
                .resourceCount(cleanResources.size())
                .build());
    }

    private AgentSkill requireExistingSkill(String name) {
        if (name == null || name.isBlank()) {
            throw BusinessException.badRequest("Skill 名称不能为空");
        }
        AgentSkill skill = skillRepositoryManager.findSkill(name.trim());
        if (skill == null) {
            throw BusinessException.notFound("Skill 不存在：" + name);
        }
        return skill;
    }

    private Map<String, String> sanitizeResources(Map<String, String> rawResources) {
        if (rawResources == null || rawResources.isEmpty()) {
            return Map.of();
        }
        int maxBytes = properties.getSkill().getMaxResourceBytes();
        Map<String, String> clean = new LinkedHashMap<>(rawResources.size());
        for (Map.Entry<String, String> entry : rawResources.entrySet()) {
            String rawPath = entry.getKey();
            String content = entry.getValue() != null ? entry.getValue() : "";
            if (rawPath == null || rawPath.isBlank()) {
                throw BusinessException.badRequest("资源文件路径不能为空");
            }
            String normalized = rawPath.trim().replace('\\', '/');
            while (normalized.startsWith("./")) {
                normalized = normalized.substring(2);
            }
            if (normalized.isEmpty() || normalized.startsWith("/") || normalized.contains("..")
                    || normalized.indexOf('\0') >= 0) {
                throw BusinessException.badRequest("资源文件路径非法：" + rawPath);
            }
            if (content.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
                throw BusinessException.of(
                        ErrorCodeEnum.FILE_SIZE_EXCEEDED,
                        "资源文件 " + normalized + " 超过单文件体积上限（" + maxBytes + " bytes）");
            }
            clean.put(normalized, content);
        }
        return clean;
    }

    private static Map<String, Object> copyMetadata(AgentSkill skill) {
        Map<String, Object> copy = new LinkedHashMap<>(8);
        if (skill != null && skill.getMetadata() != null) {
            copy.putAll(skill.getMetadata());
        }
        return copy;
    }

    private static void applyAuditMetadata(
            Map<String, Object> metadata, boolean enabled, String scanVerdict, Long operatorUserId, String updatedAt) {
        metadata.put(EnabledSkillRepositoryDecorator.META_ENABLED, enabled);
        if (scanVerdict != null) {
            metadata.put(META_SCAN_VERDICT, scanVerdict);
        }
        metadata.put(META_UPDATED_BY, operatorUserId);
        metadata.put(META_UPDATED_AT, updatedAt != null ? updatedAt : OffsetDateTime.now().toString());
    }

    private static String readMetaString(AgentSkill skill, String key) {
        Object val = skill.getMetadataValue(key);
        if (val == null) {
            return null;
        }
        String text = String.valueOf(val).trim();
        return text.isEmpty() ? null : text;
    }

    private static SkillSummaryVO toSummaryVO(AgentSkill skill) {
        int resCount = skill.getResources() != null ? skill.getResources().size() : 0;
        return SkillSummaryVO.builder()
                .name(skill.getName())
                .description(skill.getDescription())
                .source(skill.getSource())
                .enabled(EnabledSkillRepositoryDecorator.isEnabled(skill))
                .resourceCount(resCount)
                .scanVerdict(readMetaString(skill, META_SCAN_VERDICT))
                .gitRepoUrl(readMetaString(skill, META_GIT_REPO_URL))
                .gitBranch(readMetaString(skill, META_GIT_BRANCH))
                .updatedAt(readMetaString(skill, META_UPDATED_AT))
                .build();
    }

    private static SkillDetailVO toDetailVO(AgentSkill skill, SkillSecurityScanner.ScanResult scan) {
        return SkillDetailVO.builder()
                .name(skill.getName())
                .description(skill.getDescription())
                .skillContent(skill.getSkillContent())
                .source(skill.getSource())
                .enabled(EnabledSkillRepositoryDecorator.isEnabled(skill))
                .scanVerdict(scan != null ? scan.verdict().name() : readMetaString(skill, META_SCAN_VERDICT))
                .gitRepoUrl(readMetaString(skill, META_GIT_REPO_URL))
                .gitBranch(readMetaString(skill, META_GIT_BRANCH))
                .updatedAt(readMetaString(skill, META_UPDATED_AT))
                .resources(skill.getResources() != null ? new LinkedHashMap<>(skill.getResources()) : Map.of())
                .findings(scan != null ? toFindingVOs(scan) : List.of())
                .build();
    }

    private static List<SkillScanFindingVO> toFindingVOs(SkillSecurityScanner.ScanResult scan) {
        if (scan == null || scan.findings() == null || scan.findings().isEmpty()) {
            return List.of();
        }
        return scan.findings().stream()
                .map(f -> SkillScanFindingVO.builder()
                        .patternId(f.patternId())
                        .severity(f.severity() != null ? f.severity().name() : "")
                        .category(f.category() != null ? f.category().name() : "")
                        .file(f.file())
                        .line(f.line())
                        .description(f.description())
                        .build())
                .toList();
    }
}
