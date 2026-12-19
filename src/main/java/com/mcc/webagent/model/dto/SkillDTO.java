package com.mcc.webagent.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 平台 Skill 统一数据传输对象（收口保存、启停切换与 Git 导入参数；严格遵循阿里规约，布尔字段不加 {@code is} 前缀）。
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkillDTO {

    /** Skill 唯一名称。 */
    @NotBlank(message = "Skill 名称不能为空")
    @Pattern(regexp = "^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$",
            message = "Skill 名称仅支持字母、数字、点、下划线与短横线（1-128 字符）")
    private String name;

    /** Skill 简介描述。 */
    @NotBlank(message = "Skill 简介不能为空")
    private String description;

    /** {@code SKILL.md} 正文内容。 */
    @NotBlank(message = "SKILL.md 正文不能为空")
    private String skillContent;

    /** 来源标识（如 {@code manual} / {@code git}）。 */
    private String source;

    /** 启用/停用开关（保存与启停切换共用）。 */
    private Boolean enabled;

    /** 同名存在时是否覆盖。 */
    private Boolean overwrite;

    /** 附加脚本/参考资源（相对路径 -> UTF-8 文本）。 */
    private Map<String, String> resources;

    /** 公开 HTTPS Git 仓库地址（Git 导入时由服务层统一校验）。 */
    private String repoUrl;

    /** Git 分支名（默认 {@code main}）。 */
    private String branch;

    /** Git 仓库内可选子目录路径。 */
    private String subPath;
}
