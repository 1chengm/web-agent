package com.mcc.webagent.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 逻辑 Flex 布局树节点（{@code row} / {@code column} / {@code block}）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PptFlexNodeDTO {

    /**
     * 节点类型：row / column / block。
     */
    private String type;

    /**
     * 叶子节点（type="block"）引用的 Block ID。
     */
    private String blockId;

    /**
     * 子节点权重比例列表（长度与 children 对齐，缺省均分）。
     */
    private List<Double> ratios = new ArrayList<>();

    /**
     * 子节点间距（pt）。
     */
    private Double gapPt;

    /**
     * 容器内边距（pt）。
     */
    private Double paddingPt;

    /**
     * 子布局节点列表（仅 row/column 节点使用）。
     */
    private List<PptFlexNodeDTO> children = new ArrayList<>();
}
