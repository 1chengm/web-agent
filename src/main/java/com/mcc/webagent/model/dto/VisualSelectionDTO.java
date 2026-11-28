package com.mcc.webagent.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.Map;

/**
 * 覆盖 WebApp + PPT 双画布的可视化点选目标统一 DTO。
 * <ul>
 *   <li>{@code kind = "web_element"}：包含组件内部 {@code filePath:line:column}、父调用点 {@code ownerFilePath:ownerLine:ownerColumn}、
 *       {@code tagName}、{@code selector}、{@code htmlSnippet}、{@code computedStyles}</li>
 *   <li>{@code kind = "ppt_block"}：包含 {@code deckId}、{@code pageIndex}、{@code blockId}、{@code blockType}</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class VisualSelectionDTO {

    public static final String KIND_WEB_ELEMENT = "web_element";
    public static final String KIND_PPT_BLOCK = "ppt_block";

    /**
     * 选中目标类型：{@code "web_element"} 或 {@code "ppt_block"}。
     */
    private String kind;

    /**
     * 目标可见文本摘录（服务端截断至 200 字符）。
     */
    private String textSnippet;

    // ==================== web_element 字段 ====================

    private Long siteId;

    private Integer version;

    private String filePath;

    private Integer line;

    private Integer column;

    private String ownerFilePath;

    private Integer ownerLine;

    private Integer ownerColumn;

    private String tagName;

    private String selector;

    private String htmlSnippet;

    private Map<String, String> computedStyles;

    // ==================== ppt_block 字段 ====================

    private Long deckId;

    private Integer pageIndex;

    private String blockId;

    private String blockType;
}
