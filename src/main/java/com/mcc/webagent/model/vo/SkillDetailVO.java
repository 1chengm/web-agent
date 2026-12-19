package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * Skill 详情视图对象（含 {@code SKILL.md} 正文、附加资源与安全扫描报告）。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkillDetailVO {

    private String name;
    private String description;
    private String skillContent;
    private String source;
    private boolean enabled;
    private String scanVerdict;
    private String gitRepoUrl;
    private String gitBranch;
    private String updatedAt;
    private Map<String, String> resources;
    private List<SkillScanFindingVO> findings;
}
