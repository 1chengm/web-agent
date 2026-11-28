package com.mcc.webagent.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * PPT 单页语义内容块 DTO，前后端与 Apache POI 渲染器同源共用。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PptBlockDTO {

    private String id;

    /**
     * 语义类型：text / bullets / kpi / table / chart / image / callout / timeline。
     */
    private String type;

    /**
     * 可选语义角色或视觉变体（如 display / subtitle / body / card / accent）。
     */
    private String variant;

    private String title;

    private String text;

    private List<String> items = new ArrayList<>();

    private String kpiValue;

    private String kpiLabel;

    private String kpiNote;

    private List<String> headers = new ArrayList<>();

    private List<List<String>> rows = new ArrayList<>();

    /**
     * 图表类型：bar / column / line / pie。
     */
    private String chartType;

    private String chartTitle;

    private List<String> categories = new ArrayList<>();

    private List<ChartSeries> series = new ArrayList<>();

    private String imagePrompt;

    private String imageCaption;

    private String imageUrl;

    private List<String> sourceRefs = new ArrayList<>();

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ChartSeries {
        private String name;
        private List<Double> values = new ArrayList<>();
    }
}
