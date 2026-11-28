package com.mcc.webagent.model.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PptModelSerializationTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void roundTripsSlideWithStatusFlexTreeAndBlocks() throws Exception {
        PptBlockDTO titleBlock = new PptBlockDTO();
        titleBlock.setId("b1");
        titleBlock.setType("text");
        titleBlock.setText("核心架构设计");

        PptFlexNodeDTO leaf = new PptFlexNodeDTO();
        leaf.setType("block");
        leaf.setBlockId("b1");

        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("column");
        root.setGapPt(12.0);
        root.setChildren(List.of(leaf));

        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(1);
        slide.setTitle("架构总览");
        slide.setStatus(PptSlideStatusEnum.READY.getCode());
        slide.setLayoutTree(root);
        slide.setBlocks(List.of(titleBlock));

        String json = mapper.writeValueAsString(slide);
        PptSlideDTO restored = mapper.readValue(json, PptSlideDTO.class);
        assertThat(restored.getTitle()).isEqualTo("架构总览");
        assertThat(restored.getStatus()).isEqualTo("READY");
        assertThat(restored.getLayoutTree().getChildren()).hasSize(1);
        assertThat(restored.getBlocks().get(0).getText()).isEqualTo("核心架构设计");

        PptSourceSectionDTO section = new PptSourceSectionDTO(10L, "spec.pdf", "S1:1", "背景", "正文摘要");
        String secJson = mapper.writeValueAsString(section);
        PptSourceSectionDTO restoredSec = mapper.readValue(secJson, PptSourceSectionDTO.class);
        assertThat(restoredSec.getSectionRef()).isEqualTo("S1:1");
        assertThat(restoredSec.getFilename()).isEqualTo("spec.pdf");
    }
}
