package com.mcc.webagent.manager;

import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.model.dto.SkillDTO;
import io.agentscope.core.skill.AgentSkill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SkillRepositoryManagerTest {

    @Test
    void resolveGitTarget_parsesGitHubTreeAndBlobAndSkillsShAndCnbUrls() {
        SkillRepositoryManager.ResolvedGitTarget ghTree = SkillRepositoryManager.resolveGitTarget(SkillDTO.builder()
                .repoUrl("https://github.com/vercel-labs/agent-browser/tree/main/skills/agent-browser")
                .build());
        assertThat(ghTree.cloneUrl()).isEqualTo("https://github.com/vercel-labs/agent-browser.git");
        assertThat(ghTree.branch()).isEqualTo("main");
        assertThat(ghTree.subPath()).isEqualTo("skills/agent-browser");

        SkillRepositoryManager.ResolvedGitTarget ghBlob = SkillRepositoryManager.resolveGitTarget(SkillDTO.builder()
                .repoUrl("https://github.com/vercel-labs/agent-browser/blob/dev/skills/agent-browser/SKILL.md")
                .build());
        assertThat(ghBlob.cloneUrl()).isEqualTo("https://github.com/vercel-labs/agent-browser.git");
        assertThat(ghBlob.branch()).isEqualTo("dev");
        assertThat(ghBlob.subPath()).isEqualTo("skills/agent-browser");

        SkillRepositoryManager.ResolvedGitTarget skillsSh = SkillRepositoryManager.resolveGitTarget(SkillDTO.builder()
                .repoUrl("https://skills.sh/vercel-labs/agent-browser/agent-browser")
                .build());
        assertThat(skillsSh.cloneUrl()).isEqualTo("https://github.com/vercel-labs/agent-browser.git");
        assertThat(skillsSh.branch()).isNull();
        assertThat(skillsSh.subPath()).isEqualTo("agent-browser");

        SkillRepositoryManager.ResolvedGitTarget cnb = SkillRepositoryManager.resolveGitTarget(SkillDTO.builder()
                .repoUrl("https://cnb.cool/1chengm/my-skills/-/tree/main/skills/chart")
                .build());
        assertThat(cnb.cloneUrl()).isEqualTo("https://cnb.cool/1chengm/my-skills.git");
        assertThat(cnb.branch()).isEqualTo("main");
        assertThat(cnb.subPath()).isEqualTo("skills/chart");

        SkillRepositoryManager.ResolvedGitTarget explicitSkillMdSubPath = SkillRepositoryManager.resolveGitTarget(SkillDTO.builder()
                .repoUrl("https://github.com/vercel-labs/agent-browser")
                .subPath("skills/agent-browser/SKILL.md")
                .build());
        assertThat(explicitSkillMdSubPath.subPath()).isEqualTo("skills/agent-browser");
    }

    @Test
    void resolveGitTarget_rejectsDisallowedHostOrTraversal() {
        assertThatThrownBy(() -> SkillRepositoryManager.resolveGitTarget(SkillDTO.builder()
                .repoUrl("http://127.0.0.1/evil/repo")
                .build())).isInstanceOf(BusinessException.class);

        assertThatThrownBy(() -> SkillRepositoryManager.resolveGitTarget(SkillDTO.builder()
                .repoUrl("https://github.com/org/repo")
                .subPath("../etc")
                .build())).isInstanceOf(BusinessException.class);
    }

    @Test
    void discoverSkillsInDirectory_supportsRootSingleDirAndSkillsFallback(@TempDir Path repoRoot) throws Exception {
        Path findSkillDir = repoRoot.resolve("skills/find-skills");
        Path browserSkillDir = repoRoot.resolve("skills/agent-browser");
        Path ignoredDir = repoRoot.resolve("node_modules/fake-skill");
        Files.createDirectories(findSkillDir);
        Files.createDirectories(browserSkillDir);
        Files.createDirectories(ignoredDir);

        Files.writeString(findSkillDir.resolve("SKILL.md"),
                "---\nname: find-skills\ndescription: Discover skills\n---\n# Find Skills\n");
        Files.writeString(browserSkillDir.resolve("SKILL.md"),
                "---\nname: agent-browser\ndescription: Browser automation\n---\n# Agent Browser\n");
        Files.writeString(ignoredDir.resolve("SKILL.md"),
                "---\nname: ignored\ndescription: Should skip\n---\n# Ignored\n");

        // 1. 留空自动递归发现全部有效 Skill（跳过 node_modules）
        List<AgentSkill> all = SkillRepositoryManager.discoverSkillsInDirectory(repoRoot, null, "git");
        assertThat(all).extracting(AgentSkill::getName).containsExactlyInAnyOrder("find-skills", "agent-browser");

        // 2. 直接填单个 Skill 目录 skills/agent-browser
        List<AgentSkill> direct = SkillRepositoryManager.discoverSkillsInDirectory(repoRoot, "skills/agent-browser", "git");
        assertThat(direct).extracting(AgentSkill::getName).containsExactly("agent-browser");

        // 3. 省略 skills/ 前缀仅填 find-skills，自动回退匹配 skills/find-skills
        List<AgentSkill> fallback = SkillRepositoryManager.discoverSkillsInDirectory(repoRoot, "find-skills", "git");
        assertThat(fallback).extracting(AgentSkill::getName).containsExactly("find-skills");
    }
}
