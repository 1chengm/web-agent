package com.mcc.webagent.manager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptFlexNodeDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.VectorPlaceholderImageProvider;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PptxRenderManagerTest {

    @Test
    void rendersNativeTableFourChartTypesVectorImageAndSpeakerNotesWithVerifiedReadback() throws Exception {
        PptCatalogManager catalog = new PptCatalogManager(new ObjectMapper(), new WebAgentProperties());
        catalog.init();
        PptThemeDTO theme = catalog.getThemeOrDefault("editorial");

        PptxRenderManager renderer = new PptxRenderManager(
                new PptLayoutSolverManager(),
                new VectorPlaceholderImageProvider());

        PptSlideDTO slide1 = buildRichSlide(1, "bar");
        PptSlideDTO slide2 = buildChartOnlySlide(2, "column");
        PptSlideDTO slide3 = buildChartOnlySlide(3, "line");
        PptSlideDTO slide4 = buildChartOnlySlide(4, "pie");

        PptxRenderManager.RenderResult result = renderer.renderAndVerify(
                "年度架构汇报", List.of(slide1, slide2, slide3, slide4), theme, Map.of());

        assertThat(result.pptxBytes()).isNotEmpty();
        assertThat(result.report().isPassed()).isTrue();
        assertThat(result.report().getSlideCount()).isEqualTo(4);
        assertThat(result.report().getWidthPt()).isEqualTo(960);
        assertThat(result.report().getHeightPt()).isEqualTo(540);
        assertThat(result.report().getTableCount()).isEqualTo(1);
        assertThat(result.report().getChartCount()).isEqualTo(4);

        try (XMLSlideShow readback = new XMLSlideShow(new ByteArrayInputStream(result.pptxBytes()))) {
            assertThat(readback.getSlides()).hasSize(4);
            assertThat(readback.getNotesSlide(readback.getSlides().get(0))).isNotNull();
        }
    }

    private static PptSlideDTO buildRichSlide(int pageIndex, String chartType) {
        PptBlockDTO bullets = new PptBlockDTO();
        bullets.setId("b_bullets");
        bullets.setType("bullets");
        bullets.setTitle("核心亮点");
        bullets.setItems(List.of("纯 Java 原生渲染", "零 Docker 与零 AWT 字体依赖"));

        PptBlockDTO table = new PptBlockDTO();
        table.setId("b_table");
        table.setType("table");
        table.setHeaders(List.of("指标", "数值"));
        table.setRows(List.of(List.of("延迟", "1.2s"), List.of("可用性", "99.9%")));

        PptBlockDTO chart = buildChartBlock("b_chart", chartType);

        PptBlockDTO image = new PptBlockDTO();
        image.setId("b_image");
        image.setType("image");
        image.setImagePrompt("简洁现代云架构拓扑图");
        image.setImageCaption("架构拓扑占位");

        PptFlexNodeDTO topRow = new PptFlexNodeDTO();
        topRow.setType("row");
        topRow.setGapPt(16.0);
        topRow.setRatios(List.of(1.0, 1.0));
        topRow.setChildren(List.of(blockLeaf("b_bullets"), blockLeaf("b_table")));

        PptFlexNodeDTO bottomRow = new PptFlexNodeDTO();
        bottomRow.setType("row");
        bottomRow.setGapPt(16.0);
        bottomRow.setRatios(List.of(1.3, 1.0));
        bottomRow.setChildren(List.of(blockLeaf("b_chart"), blockLeaf("b_image")));

        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("column");
        root.setGapPt(14.0);
        root.setRatios(List.of(1.0, 1.2));
        root.setChildren(List.of(topRow, bottomRow));

        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(pageIndex);
        slide.setTitle("全要素原生渲染页");
        slide.setStatus(PptSlideStatusEnum.READY.getCode());
        slide.setSpeakerNotes("重点介绍原生表格、原生图表与讲者备注同步导出能力。");
        slide.setLayoutTree(root);
        slide.setBlocks(List.of(bullets, table, chart, image));
        return slide;
    }

    private static PptSlideDTO buildChartOnlySlide(int pageIndex, String chartType) {
        PptBlockDTO chart = buildChartBlock("c1", chartType);
        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(pageIndex);
        slide.setTitle("图表类型：" + chartType);
        slide.setStatus(PptSlideStatusEnum.READY.getCode());
        slide.setLayoutTree(blockLeaf("c1"));
        slide.setBlocks(List.of(chart));
        return slide;
    }

    private static PptBlockDTO buildChartBlock(String id, String chartType) {
        PptBlockDTO.ChartSeries s1 = new PptBlockDTO.ChartSeries();
        s1.setName("2026");
        s1.setValues(List.of(32.0, 48.0, 65.0));

        PptBlockDTO chart = new PptBlockDTO();
        chart.setId(id);
        chart.setType("chart");
        chart.setChartType(chartType);
        chart.setChartTitle("季度增长趋势");
        chart.setCategories(List.of("Q1", "Q2", "Q3"));
        chart.setSeries(List.of(s1));
        return chart;
    }

    private static PptFlexNodeDTO blockLeaf(String blockId) {
        PptFlexNodeDTO n = new PptFlexNodeDTO();
        n.setType("block");
        n.setBlockId(blockId);
        return n;
    }
}
