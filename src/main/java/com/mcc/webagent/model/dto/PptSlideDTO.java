package com.mcc.webagent.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 单页 PPT 幻灯片模型（含单页状态、讲者备注、Flex 布局树与语义块列表）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PptSlideDTO {

    private int pageIndex;

    private String title;

    /**
     * 单页状态：PENDING / READY / FALLBACK / FAILED。
     */
    private String status = PptSlideStatusEnum.PENDING.getCode();

    private String speakerNotes;

    private PptFlexNodeDTO layoutTree;

    private List<PptBlockDTO> blocks = new ArrayList<>();
}
