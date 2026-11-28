package com.mcc.webagent.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * PPT 视觉主题定义（唯一数据源位于后端 {@code classpath:ppt/themes/*.json}，通过 API 下发前端）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PptThemeDTO {

    private String id;

    private String name;

    private String description;

    private Palette palette = new Palette();

    private Fonts fonts = new Fonts();

    private ShapeStyle shape = new ShapeStyle();

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Palette {
        private String background;
        private String surface;
        private String ink;
        private String inkSoft;
        private String inkMuted;
        private String accent;
        private String accentSoft;
        private String line;
        private String lineStrong;
        private List<String> chartSeries = new ArrayList<>();
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Fonts {
        private String displayWeb;
        private String bodyWeb;
        private String pptxLatin;
        private String pptxDisplayEastAsian;
        private String pptxEastAsian;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ShapeStyle {
        private double radiusPt = 6.0;
        private double borderWidthPt = 1.0;
        private String bulletMarker = "dot";
    }
}
