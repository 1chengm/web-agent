package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.SkillDTO;
import com.mcc.webagent.model.vo.SkillDetailVO;
import com.mcc.webagent.model.vo.SkillGitImportResultVO;
import com.mcc.webagent.model.vo.SkillSummaryVO;

import java.util.List;

/**
 * 平台 Skill 领域服务接口（仅面向 HTTP 同步管理与查询请求，操作人审计 ID 在服务层统一从用户上下文读取）。
 *
 * @author web-agent
 * @since 2026-12-19
 */
public interface SkillService {

    /** 查询全部 Skill 摘要列表（含启用/停用状态与扫描结论）。 */
    List<SkillSummaryVO> listAllSkills();

    /** 查询当前对任务会话可见的已启用 Skill 轻量摘要列表。 */
    List<SkillSummaryVO> listAvailableSkills();

    /** 查询 Skill 完整详情（含 {@code SKILL.md}、附加资源与实时安全扫描发现）。 */
    SkillDetailVO getSkillDetail(String name);

    /** 新增或更新单个 Skill（强制经由 {@code SkillSecurityScanner} 门禁）。 */
    SkillDetailVO saveSkill(SkillDTO dto);

    /** 更新指定 Skill 的启用/停用状态。 */
    SkillSummaryVO updateSkillStatus(SkillDTO dto);

    /** 删除指定 Skill 及其全部附加资源。 */
    void deleteSkill(SkillDTO dto);

    /** 从受控公开 HTTPS Git 仓库一步式拉取、扫描并导入 Skill。 */
    SkillGitImportResultVO importFromGit(SkillDTO dto);
}
