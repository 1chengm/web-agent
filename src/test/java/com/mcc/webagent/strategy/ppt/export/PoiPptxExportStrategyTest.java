package com.mcc.webagent.strategy.ppt.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.PptCatalogManager;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptFlexNodeDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderExecutor;
import com.mcc.webagent.strategy.ppt.block.impl.BulletsBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.CalloutBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.ChartBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.ImageBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.KpiBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.TableBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.TextBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.block.impl.TimelineBlockRenderStrategy;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategy;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

class PoiPptxExportStrategyTest {

    @Test
    void rendersNativeTableFourChartTypesTimelineCalloutKpiAndEmbeddedPngWithoutCorruptNotes() throws Exception {
        PptCatalogManager catalog = new PptCatalogManager(new ObjectMapper(), new WebAgentProperties());
        catalog.init();
        PptThemeDTO theme = catalog.getThemeOrDefault("editorial");

        PptBlockRenderExecutor blockRenderExecutor = new PptBlockRenderExecutor(List.of(
                new TextBlockRenderStrategy(),
                new BulletsBlockRenderStrategy(),
                new CalloutBlockRenderStrategy(),
                new KpiBlockRenderStrategy(),
                new TimelineBlockRenderStrategy(),
                new TableBlockRenderStrategy(),
                new ChartBlockRenderStrategy(),
                new ImageBlockRenderStrategy()));
        PptxExportStrategy renderer = new PoiPptxExportStrategy(blockRenderExecutor);

        byte[] samplePng = createSamplePng(160, 90);
        Map<String, PptImageStrategy.ImageAsset> preResolved = Map.of(
                "1:b_image", new PptImageStrategy.ImageAsset(samplePng, "image/png", "架构拓扑图"));

        PptSlideDTO slide1 = buildRichSlide(1, "bar");
        PptSlideDTO slide2 = buildTimelineCalloutAndKpiSlide(2);
        PptSlideDTO slide3 = buildChartOnlySlide(3, "column");
        PptSlideDTO slide4 = buildChartOnlySlide(4, "line");
        PptSlideDTO slide5 = buildChartOnlySlide(5, "pie");

        PptxExportStrategy.RenderResult result = renderer.renderAndVerify(
                "年度架构汇报", List.of(slide1, slide2, slide3, slide4, slide5), theme, preResolved);

        assertThat(result.pptxBytes()).isNotEmpty();
        assertThat(result.report().isPassed()).isTrue();
        assertThat(result.report().getSlideCount()).isEqualTo(5);
        assertThat(result.report().getWidthPt()).isEqualTo(960);
        assertThat(result.report().getHeightPt()).isEqualTo(540);
        assertThat(result.report().getTableCount()).isEqualTo(1);
        assertThat(result.report().getChartCount()).isEqualTo(4);

        try (XMLSlideShow readback = new XMLSlideShow(new ByteArrayInputStream(result.pptxBytes()))) {
            assertThat(readback.getSlides()).hasSize(5);
            for (XSLFSlide s : readback.getSlides()) {
                assertThat(s.getNotes()).isNull();
                for (XSLFShape sh : s.getShapes()) {
                    if (sh instanceof XSLFTextShape ts && ts.getTextBody() != null) {
                        assertThat(ts.getTextParagraphs()).isNotEmpty();
                    }
                }
            }
            long picCount = readback.getSlides().get(0).getShapes().stream()
                    .filter(XSLFPictureShape.class::isInstance)
                    .count();
            assertThat(picCount).isEqualTo(1L);
        }

        Pattern tcTxBodyPattern = Pattern.compile("<a:tc\\b[^>]*>.*?<a:txBody>(.*?)</a:txBody>", Pattern.DOTALL);
        int inspectedTableCells = 0;
        int inspectedCharts = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(result.pptxBytes()))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                assertThat(name).doesNotContain("notesSlide");
                assertThat(name).doesNotEndWith(".xlsx");
                if (name.startsWith("ppt/slides/slide") && name.endsWith(".xml")) {
                    String xml = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                    Matcher matcher = tcTxBodyPattern.matcher(xml);
                    while (matcher.find()) {
                        inspectedTableCells++;
                        String txBody = matcher.group(1);
                        assertThat(txBody).contains("<a:bodyPr");
                        assertThat(txBody.indexOf("<a:bodyPr")).isLessThan(txBody.indexOf("<a:p"));
                    }
                } else if (name.startsWith("ppt/charts/chart") && name.endsWith(".xml")) {
                    inspectedCharts++;
                    String xml = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                    assertThat(xml).doesNotContain("axId val=\"0\"");
                    assertThat(xml).doesNotContain("crossAx val=\"0\"");
                    assertThat(xml).doesNotContain("<c:externalData");
                }
            }
        }
        assertThat(inspectedTableCells).isEqualTo(6);
        assertThat(inspectedCharts).isEqualTo(4);
    }

    private static byte[] createSamplePng(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                img.setRGB(x, y, new Color(180, 67, 43).getRGB());
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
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
        slide.setSpeakerNotes("重点介绍原生表格、原生图表与 AI 配图嵌入能力。");
        slide.setLayoutTree(root);
        slide.setBlocks(List.of(bullets, table, chart, image));
        return slide;
    }

    private static PptSlideDTO buildTimelineCalloutAndKpiSlide(int pageIndex) {
        PptBlockDTO timeline = new PptBlockDTO();
        timeline.setId("b_tl");
        timeline.setType("timeline");
        timeline.setTitle("能力跃迁时间线");
        timeline.setItems(List.of("L0 启程", "L1 语言基础", "L2 并发与 JVM"));

        PptBlockDTO callout = new PptBlockDTO();
        callout.setId("b_co");
        callout.setType("callout");
        callout.setTitle("岗位定位");
        callout.setText("L1-L2 初级开发 → L3 独立交付中级 → L4 高级/架构");

        PptBlockDTO kpi = new PptBlockDTO();
        kpi.setId("b_kpi");
        kpi.setType("kpi");
        kpi.setKpiValue("99.9%");
        kpi.setKpiLabel("系统可用性");
        kpi.setKpiNote("全年 SLA 达标");

        PptFlexNodeDTO bottomRow = new PptFlexNodeDTO();
        bottomRow.setType("row");
        bottomRow.setGapPt(16.0);
        bottomRow.setRatios(List.of(1.4, 1.0));
        bottomRow.setChildren(List.of(blockLeaf("b_co"), blockLeaf("b_kpi")));

        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("column");
        root.setGapPt(16.0);
        root.setRatios(List.of(1.5, 1.0));
        root.setChildren(List.of(blockLeaf("b_tl"), bottomRow));

        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(pageIndex);
        slide.setTitle("全景路线图：能力跃迁");
        slide.setStatus(PptSlideStatusEnum.READY.getCode());
        slide.setLayoutTree(root);
        slide.setBlocks(List.of(timeline, callout, kpi));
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
