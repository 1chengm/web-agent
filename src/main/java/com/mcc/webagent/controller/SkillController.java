package com.mcc.webagent.controller;

import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.model.dto.SkillDTO;
import com.mcc.webagent.model.vo.SkillDetailVO;
import com.mcc.webagent.model.vo.SkillGitImportResultVO;
import com.mcc.webagent.model.vo.SkillSummaryVO;
import com.mcc.webagent.service.SkillService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 统一 Skill 仓库控制器（{@code /api/skills/**}）：
 * <ul>
 *   <li>{@code GET /api/skills/available} 面向全体登录用户返回已启用技能简介目录；</li>
 *   <li>写操作均通过 {@link SkillDTO} 参数化对象定位目标（避免用可变名称做路径段并与 {@code /available} 冲突），
 *       后续按 {@code id} 或个人归属扩展时 URL 与方法签名零破坏。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-19
 */
@RestController
@RequestMapping("/api/skills")
@RequiredArgsConstructor
public class SkillController {

    private final SkillService skillService;

    @GetMapping("/available")
    public Result<List<SkillSummaryVO>> available() {
        return Result.ok(skillService.listAvailableSkills());
    }

    @GetMapping
    public Result<List<SkillSummaryVO>> list() {
        return Result.ok(skillService.listAllSkills());
    }

    @GetMapping("/detail")
    public Result<SkillDetailVO> detail(@RequestParam("name") String name) {
        return Result.ok(skillService.getSkillDetail(name));
    }

    @PostMapping("/save")
    public Result<SkillDetailVO> save(@Valid @RequestBody SkillDTO request) {
        return Result.ok(skillService.saveSkill(request));
    }

    @PostMapping("/status")
    public Result<SkillSummaryVO> updateStatus(@RequestBody SkillDTO request) {
        return Result.ok(skillService.updateSkillStatus(request));
    }

    @PostMapping("/delete")
    public Result<Void> delete(@RequestBody SkillDTO request) {
        skillService.deleteSkill(request);
        return Result.ok();
    }

    @PostMapping("/import-git")
    public Result<SkillGitImportResultVO> importGit(@RequestBody SkillDTO request) {
        return Result.ok(skillService.importFromGit(request));
    }
}
