package com.mcc.webagent.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 参考文档解析后的结构化段落切片（缓存至 {@code ppt_deck.source_summary} JSONB）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class PptSourceSectionDTO {

    private Long artifactId;

    private String filename;

    /**
     * 切片引用编号（如 S1:1、S1:2）。
     */
    private String sectionRef;

    private String heading;

    private String content;
}
