package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Skill 安全扫描单项发现视图对象。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkillScanFindingVO {

    private String patternId;
    private String severity;
    private String category;
    private String file;
    private int line;
    private String description;
}
