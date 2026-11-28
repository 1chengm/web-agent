package com.mcc.webagent.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * PPT 结构化大纲模型（阶段 1 OUTLINE 产物，供人工 HITL 确认与编辑）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PptOutlineDTO {

    private String title;

    private String subtitle;

    private String audience;

    private String tone;

    private List<SlideOutlineItem> slides = new ArrayList<>();

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SlideOutlineItem {
        private int pageIndex;
        private String title;
        private String layoutHint;
        private List<String> keyPoints = new ArrayList<>();
        private String visualHint;
        private List<String> sourceRefs = new ArrayList<>();
    }
}
