package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Skill 摘要视图对象（统一用于可用技能目录与技能管理列表）。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkillSummaryVO {

    private String name;
    private String description;
    private String source;
    private boolean enabled;
    private int resourceCount;
    private String scanVerdict;
    private String gitRepoUrl;
    private String gitBranch;
    private String updatedAt;
}
