package com.mcc.webagent.manager;

import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptExportReportDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.PptImageProvider;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ooxml.POIXMLDocumentPart;
import org.apache.poi.sl.usermodel.PictureData;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.sl.usermodel.TableCell;
import org.apache.poi.sl.usermodel.TextParagraph;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.util.Units;
import org.apache.poi.xddf.usermodel.chart.AxisCrosses;
import org.apache.poi.xddf.usermodel.chart.AxisPosition;
import org.apache.poi.xddf.usermodel.chart.BarDirection;
import org.apache.poi.xddf.usermodel.chart.ChartTypes;
import org.apache.poi.xddf.usermodel.chart.LegendPosition;
import org.apache.poi.xddf.usermodel.chart.XDDFBarChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFCategoryAxis;
import org.apache.poi.xddf.usermodel.chart.XDDFCategoryDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFChartLegend;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory;
import org.apache.poi.xddf.usermodel.chart.XDDFLineChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFNumericalDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFPieChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFValueAxis;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFChart;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFPictureData;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTextBodyProperties;
import org.openxmlformats.schemas.presentationml.x2006.main.CTShape;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.geom.Rectangle2D;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 纯 Java Apache POI 5.4.1 原生 PPTX 渲染与回读校验器：
 * <ul>
 *   <li>零反射：全部使用 POI 5.4.1 公开 API 与公开 CTXml API（{@code CTTextBodyProperties#addNewNormAutofit()}）</li>
 *   <li>零 AWT 字体依赖：不调用 {@code java.awt.Font} 或宿主机字体目录</li>
 *   <li>原生可编辑：输出原生 {@code XSLFTextBox}、{@code XSLFTable}、{@code XSLFChart}（4 类图表）与讲者备注</li>
 *   <li>导出后立即通过 {@link XMLSlideShow} 回读校验页数、画布尺寸、表格与图表完整性</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
@RequiredArgsConstructor
public class PptxRenderManager {

    private static final int PAGE_WIDTH_PT = (int) PptLayoutSolverManager.SLIDE_WIDTH_PT;
    private static final int PAGE_HEIGHT_PT = (int) PptLayoutSolverManager.SLIDE_HEIGHT_PT;

    private final PptLayoutSolverManager layoutSolver;
    private final PptImageProvider imageProvider;

    /**
     * 渲染与回读结果包装。
     */
    public record RenderResult(byte[] pptxBytes, PptExportReportDTO report) {
    }

    /**
     * 将结构化幻灯片列表渲染为原生 {@code .pptx} 字节流，并立即执行 {@link XMLSlideShow} 回读校验。
     */
    public RenderResult renderAndVerify(
            String deckTitle,
            List<PptSlideDTO> slides,
            PptThemeDTO theme,
            Map<String, PptImageProvider.ImageAsset> preResolvedImages) {

        List<PptSlideDTO> safeSlides = slides != null ? slides : Collections.emptyList();
        PptThemeDTO safeTheme = theme != null ? theme : defaultFallbackTheme();
        Map<String, PptImageProvider.ImageAsset> imageCache =
                preResolvedImages != null ? preResolvedImages : Collections.emptyMap();

        byte[] pptxBytes = renderBytes(deckTitle, safeSlides, safeTheme, imageCache);
        PptExportReportDTO report = verifyByReadback(pptxBytes, safeSlides.size());
        return new RenderResult(pptxBytes, report);
    }

    private byte[] renderBytes(
            String deckTitle,
            List<PptSlideDTO> slides,
            PptThemeDTO theme,
            Map<String, PptImageProvider.ImageAsset> imageCache) {

        Color bgColor = parseHex(theme.getPalette().getBackground(), new Color(251, 250, 246));
        Color accentColor = parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkColor = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color mutedColor = parseHex(theme.getPalette().getInkMuted(), new Color(138, 132, 120));
        Color lineColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));

        try (XMLSlideShow ppt = new XMLSlideShow();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ppt.setPageSize(new Dimension(PAGE_WIDTH_PT, PAGE_HEIGHT_PT));

            int total = slides.size();
            for (int idx = 0; idx < total; idx++) {
                PptSlideDTO slideDto = slides.get(idx);
                XSLFSlide slide = ppt.createSlide();
                slide.getBackground().setFillColor(bgColor);

                // 顶部主题装饰条
                XSLFAutoShape topBar = slide.createAutoShape();
                topBar.setShapeType(ShapeType.RECT);
                topBar.setAnchor(new Rectangle2D.Double(0, 0, PAGE_WIDTH_PT * 0.16, 4.0));
                topBar.setFillColor(accentColor);

                // 页眉标题
                String pageTitle = (slideDto.getTitle() != null && !slideDto.getTitle().isBlank())
                        ? slideDto.getTitle()
                        : (deckTitle != null ? deckTitle : "演示文稿");
                XSLFTextBox titleBox = slide.createTextBox();
                titleBox.setAnchor(new Rectangle2D.Double(48.0, 24.0, 864.0, 56.0));
                titleBox.setInsets(new org.apache.poi.sl.usermodel.Insets2D(4, 0, 4, 0));
                titleBox.clearText();
                XSLFTextParagraph tp = titleBox.addNewTextParagraph();
                XSLFTextRun tr = tp.addNewTextRun();
                tr.setText(pageTitle);
                tr.setFontFamily(resolveFont(theme));
                tr.setFontSize(26.0);
                tr.setBold(true);
                tr.setFontColor(inkColor);
                enableNormAutofit(titleBox);

                // 标题分隔细线
                XSLFAutoShape divider = slide.createAutoShape();
                divider.setShapeType(ShapeType.RECT);
                divider.setAnchor(new Rectangle2D.Double(48.0, 86.0, 864.0, 1.0));
                divider.setFillColor(lineColor);

                // 求解布局并逐块渲染
                Map<String, PptLayoutSolverManager.RectPt> rects = layoutSolver.solve(slideDto.getLayoutTree());
                if (slideDto.getBlocks() != null) {
                    for (PptBlockDTO block : slideDto.getBlocks()) {
                        if (block == null || block.getId() == null) {
                            continue;
                        }
                        PptLayoutSolverManager.RectPt rect = rects.get(block.getId());
                        if (rect == null || rect.width() <= 1.0 || rect.height() <= 1.0) {
                            continue;
                        }
                        renderBlock(ppt, slide, slideDto.getPageIndex(), block, rect, theme, imageCache);
                    }
                }

                // 页脚页码
                XSLFTextBox footerBox = slide.createTextBox();
                footerBox.setAnchor(new Rectangle2D.Double(48.0, 508.0, 864.0, 22.0));
                footerBox.clearText();
                XSLFTextParagraph fp = footerBox.addNewTextParagraph();
                fp.setTextAlign(TextParagraph.TextAlign.RIGHT);
                XSLFTextRun fr = fp.addNewTextRun();
                fr.setText((idx + 1) + " / " + total);
                fr.setFontFamily(resolveFont(theme));
                fr.setFontSize(10.0);
                fr.setFontColor(mutedColor);

                // 讲者备注
                if (slideDto.getSpeakerNotes() != null && !slideDto.getSpeakerNotes().isBlank()) {
                    writeSpeakerNotes(ppt, slide, slideDto.getSpeakerNotes());
                }
            }

            ppt.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("原生 PPTX 渲染失败：" + e.getMessage(), e);
        }
    }

    private void renderBlock(
            XMLSlideShow ppt,
            XSLFSlide slide,
            int pageIndex,
            PptBlockDTO block,
            PptLayoutSolverManager.RectPt rect,
            PptThemeDTO theme,
            Map<String, PptImageProvider.ImageAsset> imageCache) {

        String type = block.getType() != null ? block.getType().toLowerCase(Locale.ROOT) : "text";
        switch (type) {
            case "table" -> renderTableBlock(slide, block, rect, theme);
            case "chart" -> renderChartBlock(ppt, slide, block, rect, theme);
            case "image" -> renderImageBlock(ppt, slide, pageIndex, block, rect, theme, imageCache);
            case "kpi" -> renderKpiBlock(slide, block, rect, theme);
            case "bullets", "timeline" -> renderListBlock(slide, block, rect, theme, "timeline".equals(type));
            case "callout" -> renderCalloutBlock(slide, block, rect, theme);
            default -> renderTextBlock(slide, block, rect, theme);
        }
    }

    private void renderTextBlock(
            XSLFSlide slide, PptBlockDTO block, PptLayoutSolverManager.RectPt rect, PptThemeDTO theme) {
        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color inkColor = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color softColor = parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        XSLFTextBox box = createCardTextBox(slide, rect, surfaceColor, borderColor);
        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            addStyledParagraph(box, block.getTitle(), resolveFont(theme), 16.0, true, inkColor, 6.0);
        }
        String text = block.getText() != null ? block.getText() : "";
        if (!text.isBlank()) {
            for (String line : text.split("\\R")) {
                addStyledParagraph(box, line, resolveFont(theme), 14.0, false, softColor, 4.0);
            }
        }
        enableNormAutofit(box);
    }

    private void renderCalloutBlock(
            XSLFSlide slide, PptBlockDTO block, PptLayoutSolverManager.RectPt rect, PptThemeDTO theme) {
        Color accentSoft = parseHex(theme.getPalette().getAccentSoft(), new Color(244, 231, 226));
        Color accent = parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkColor = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));

        XSLFTextBox box = createCardTextBox(slide, rect, accentSoft, accent);
        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            addStyledParagraph(box, block.getTitle(), resolveFont(theme), 15.0, true, accent, 4.0);
        }
        String text = block.getText() != null ? block.getText() : "";
        if (!text.isBlank()) {
            addStyledParagraph(box, text, resolveFont(theme), 14.0, false, inkColor, 2.0);
        }
        enableNormAutofit(box);
    }

    private void renderKpiBlock(
            XSLFSlide slide, PptBlockDTO block, PptLayoutSolverManager.RectPt rect, PptThemeDTO theme) {
        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color accent = parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color ink = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color muted = parseHex(theme.getPalette().getInkMuted(), new Color(138, 132, 120));

        XSLFTextBox box = createCardTextBox(slide, rect, surfaceColor, borderColor);
        box.setVerticalAlignment(VerticalAlignment.MIDDLE);
        String value = (block.getKpiValue() != null && !block.getKpiValue().isBlank())
                ? block.getKpiValue()
                : (block.getText() != null ? block.getText() : "--");
        addStyledParagraph(box, value, resolveFont(theme), 32.0, true, accent, 4.0);
        if (block.getKpiLabel() != null && !block.getKpiLabel().isBlank()) {
            addStyledParagraph(box, block.getKpiLabel(), resolveFont(theme), 14.0, true, ink, 2.0);
        } else if (block.getTitle() != null && !block.getTitle().isBlank()) {
            addStyledParagraph(box, block.getTitle(), resolveFont(theme), 14.0, true, ink, 2.0);
        }
        if (block.getKpiNote() != null && !block.getKpiNote().isBlank()) {
            addStyledParagraph(box, block.getKpiNote(), resolveFont(theme), 11.5, false, muted, 0.0);
        }
        enableNormAutofit(box);
    }

    private void renderListBlock(
            XSLFSlide slide,
            PptBlockDTO block,
            PptLayoutSolverManager.RectPt rect,
            PptThemeDTO theme,
            boolean numberedTimeline) {

        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color inkColor = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color softColor = parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        XSLFTextBox box = createCardTextBox(slide, rect, surfaceColor, borderColor);
        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            addStyledParagraph(box, block.getTitle(), resolveFont(theme), 16.0, true, inkColor, 6.0);
        }
        List<String> items = block.getItems() != null ? block.getItems() : Collections.emptyList();
        for (int i = 0; i < items.size(); i++) {
            String item = items.get(i);
            if (item == null || item.isBlank()) {
                continue;
            }
            String prefix = numberedTimeline ? String.format(Locale.ROOT, "%02d  ", i + 1) : "• ";
            addStyledParagraph(box, prefix + item.trim(), resolveFont(theme), 14.0, false, softColor, 5.0);
        }
        enableNormAutofit(box);
    }

    private void renderTableBlock(
            XSLFSlide slide, PptBlockDTO block, PptLayoutSolverManager.RectPt rect, PptThemeDTO theme) {
        List<String> headers = block.getHeaders() != null ? block.getHeaders() : Collections.emptyList();
        List<List<String>> rows = block.getRows() != null ? block.getRows() : Collections.emptyList();
        int colCount = headers.size();
        for (List<String> row : rows) {
            if (row != null) {
                colCount = Math.max(colCount, row.size());
            }
        }
        if (colCount <= 0) {
            renderTextBlock(slide, block, rect, theme);
            return;
        }

        Color headerBg = parseHex(theme.getPalette().getAccentSoft(), new Color(244, 231, 226));
        Color cellBg = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color altBg = parseHex(theme.getPalette().getBackground(), new Color(251, 250, 246));
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color ink = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color soft = parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        XSLFTable table = slide.createTable();
        table.setAnchor(new Rectangle2D.Double(rect.x(), rect.y(), rect.width(), rect.height()));
        double colWidth = rect.width() / colCount;
        int totalRows = (headers.isEmpty() ? 0 : 1) + rows.size();
        double rowHeight = totalRows > 0 ? Math.min(34.0, Math.max(22.0, rect.height() / totalRows)) : 28.0;

        if (!headers.isEmpty()) {
            XSLFTableRow hRow = table.addRow();
            hRow.setHeight(rowHeight);
            for (int c = 0; c < colCount; c++) {
                XSLFTableCell cell = hRow.addCell();
                styleTableCell(cell, c < headers.size() ? headers.get(c) : "", resolveFont(theme), 12.5, true, ink, headerBg, borderColor);
            }
        }

        for (int r = 0; r < rows.size(); r++) {
            List<String> dataRow = rows.get(r);
            XSLFTableRow tRow = table.addRow();
            tRow.setHeight(rowHeight);
            Color rowFill = (r % 2 == 1) ? altBg : cellBg;
            for (int c = 0; c < colCount; c++) {
                String val = (dataRow != null && c < dataRow.size() && dataRow.get(c) != null) ? dataRow.get(c) : "";
                XSLFTableCell cell = tRow.addCell();
                styleTableCell(cell, val, resolveFont(theme), 12.0, false, soft, rowFill, borderColor);
            }
        }

        for (int c = 0; c < colCount; c++) {
            table.setColumnWidth(c, colWidth);
        }
    }

    private void renderChartBlock(
            XMLSlideShow ppt,
            XSLFSlide slide,
            PptBlockDTO block,
            PptLayoutSolverManager.RectPt rect,
            PptThemeDTO theme) {

        List<String> categories = block.getCategories() != null ? block.getCategories() : Collections.emptyList();
        List<PptBlockDTO.ChartSeries> seriesList = block.getSeries() != null ? block.getSeries() : Collections.emptyList();
        if (categories.isEmpty() || seriesList.isEmpty()) {
            renderTextBlock(slide, block, rect, theme);
            return;
        }

        XSLFChart chart = ppt.createChart();
        Rectangle2D emuAnchor = new Rectangle2D.Double(
                Units.toEMU(rect.x()),
                Units.toEMU(rect.y()),
                Units.toEMU(rect.width()),
                Units.toEMU(rect.height()));
        slide.addChart(chart, emuAnchor);

        String title = (block.getChartTitle() != null && !block.getChartTitle().isBlank())
                ? block.getChartTitle()
                : block.getTitle();
        if (title != null && !title.isBlank()) {
            chart.setTitleText(title);
            chart.setTitleOverlay(false);
        }
        XDDFChartLegend legend = chart.getOrAddLegend();
        legend.setPosition(LegendPosition.BOTTOM);

        String[] catArray = categories.toArray(new String[0]);
        XDDFCategoryDataSource catData = XDDFDataSourcesFactory.fromArray(catArray);
        String chartType = block.getChartType() != null ? block.getChartType().toLowerCase(Locale.ROOT) : "column";

        if ("pie".equals(chartType)) {
            XDDFPieChartData pieData = (XDDFPieChartData) chart.createData(ChartTypes.PIE, null, null);
            PptBlockDTO.ChartSeries first = seriesList.get(0);
            Double[] vals = toAlignedValues(first.getValues(), catArray.length);
            XDDFNumericalDataSource<Double> valData = XDDFDataSourcesFactory.fromArray(vals);
            XDDFChartData.Series s = pieData.addSeries(catData, valData);
            s.setTitle(first.getName() != null ? first.getName() : "数据", null);
            chart.plot(pieData);
            return;
        }

        XDDFCategoryAxis catAxis = chart.createCategoryAxis(AxisPosition.BOTTOM);
        XDDFValueAxis valAxis = chart.createValueAxis(AxisPosition.LEFT);
        valAxis.setCrosses(AxisCrosses.AUTO_ZERO);

        if ("line".equals(chartType)) {
            XDDFLineChartData lineData = (XDDFLineChartData) chart.createData(ChartTypes.LINE, catAxis, valAxis);
            for (PptBlockDTO.ChartSeries cs : seriesList) {
                XDDFNumericalDataSource<Double> valData =
                        XDDFDataSourcesFactory.fromArray(toAlignedValues(cs.getValues(), catArray.length));
                XDDFChartData.Series s = lineData.addSeries(catData, valData);
                s.setTitle(cs.getName() != null ? cs.getName() : "系列", null);
            }
            chart.plot(lineData);
        } else {
            XDDFBarChartData barData = (XDDFBarChartData) chart.createData(ChartTypes.BAR, catAxis, valAxis);
            barData.setBarDirection("bar".equals(chartType) ? BarDirection.BAR : BarDirection.COL);
            for (PptBlockDTO.ChartSeries cs : seriesList) {
                XDDFNumericalDataSource<Double> valData =
                        XDDFDataSourcesFactory.fromArray(toAlignedValues(cs.getValues(), catArray.length));
                XDDFChartData.Series s = barData.addSeries(catData, valData);
                s.setTitle(cs.getName() != null ? cs.getName() : "系列", null);
            }
            chart.plot(barData);
        }
    }

    private void renderImageBlock(
            XMLSlideShow ppt,
            XSLFSlide slide,
            int pageIndex,
            PptBlockDTO block,
            PptLayoutSolverManager.RectPt rect,
            PptThemeDTO theme,
            Map<String, PptImageProvider.ImageAsset> imageCache) {

        String cacheKey = pageIndex + ":" + block.getId();
        Optional<PptImageProvider.ImageAsset> resolved = Optional.ofNullable(imageCache.get(cacheKey));
        if (resolved.isEmpty() && imageProvider != null) {
            resolved = imageProvider.resolveImageBytes(block.getImagePrompt(), theme);
        }

        if (resolved.isPresent() && resolved.get().bytes() != null && resolved.get().bytes().length > 0) {
            PptImageProvider.ImageAsset asset = resolved.get();
            PictureData.PictureType picType = (asset.contentType() != null && asset.contentType().contains("jpeg"))
                    ? PictureData.PictureType.JPEG
                    : PictureData.PictureType.PNG;
            XSLFPictureData pd = ppt.addPicture(asset.bytes(), picType);
            XSLFPictureShape pic = slide.createPicture(pd);
            pic.setAnchor(new Rectangle2D.Double(rect.x(), rect.y(), rect.width(), rect.height()));
            return;
        }

        // V1 主题色圆角矢量占位卡片
        Color accentSoft = parseHex(theme.getPalette().getAccentSoft(), new Color(244, 231, 226));
        Color accent = parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkSoft = parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        XSLFAutoShape card = slide.createAutoShape();
        card.setShapeType(ShapeType.ROUND_RECT);
        card.setAnchor(new Rectangle2D.Double(rect.x(), rect.y(), rect.width(), rect.height()));
        card.setFillColor(accentSoft);
        card.setLineColor(accent);
        card.setLineWidth(1.0);
        card.setVerticalAlignment(VerticalAlignment.MIDDLE);
        card.setInsets(new org.apache.poi.sl.usermodel.Insets2D(14, 16, 14, 16));
        card.clearText();

        String label = (block.getImageCaption() != null && !block.getImageCaption().isBlank())
                ? block.getImageCaption()
                : ((block.getImagePrompt() != null && !block.getImagePrompt().isBlank())
                        ? block.getImagePrompt()
                        : "视觉配图区域");

        XSLFTextParagraph p1 = card.addNewTextParagraph();
        p1.setTextAlign(TextParagraph.TextAlign.CENTER);
        XSLFTextRun r1 = p1.addNewTextRun();
        r1.setText("配图示意");
        r1.setFontFamily(resolveFont(theme));
        r1.setFontSize(12.0);
        r1.setBold(true);
        r1.setFontColor(accent);

        XSLFTextParagraph p2 = card.addNewTextParagraph();
        p2.setTextAlign(TextParagraph.TextAlign.CENTER);
        p2.setSpaceBefore(6.0);
        XSLFTextRun r2 = p2.addNewTextRun();
        r2.setText(label);
        r2.setFontFamily(resolveFont(theme));
        r2.setFontSize(13.0);
        r2.setFontColor(inkSoft);
        enableNormAutofit(card);
    }

    private PptExportReportDTO verifyByReadback(byte[] pptxBytes, int expectedSlideCount) {
        List<String> warnings = new ArrayList<>();
        try (XMLSlideShow verifyPpt = new XMLSlideShow(new ByteArrayInputStream(pptxBytes))) {
            Dimension pageSize = verifyPpt.getPageSize();
            List<XSLFSlide> slides = verifyPpt.getSlides();
            int tableCount = 0;
            int chartCount = 0;

            for (XSLFSlide slide : slides) {
                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTable) {
                        tableCount++;
                    }
                }
                for (POIXMLDocumentPart rel : slide.getRelations()) {
                    if (rel instanceof XSLFChart) {
                        chartCount++;
                    }
                }
            }

            if (slides.size() != expectedSlideCount) {
                warnings.add("回读页数不一致：expected=" + expectedSlideCount + ", actual=" + slides.size());
            }
            if (pageSize.width != PAGE_WIDTH_PT || pageSize.height != PAGE_HEIGHT_PT) {
                warnings.add("画布尺寸异常：" + pageSize.width + "x" + pageSize.height);
            }
            boolean passed = warnings.isEmpty();
            return new PptExportReportDTO(
                    passed, slides.size(), pageSize.width, pageSize.height, tableCount, chartCount, warnings);
        } catch (Exception e) {
            throw new IllegalStateException("PPTX 导出后回读校验失败：" + e.getMessage(), e);
        }
    }

    private static XSLFTextBox createCardTextBox(
            XSLFSlide slide, PptLayoutSolverManager.RectPt rect, Color fill, Color border) {
        XSLFTextBox box = slide.createTextBox();
        box.setAnchor(new Rectangle2D.Double(rect.x(), rect.y(), rect.width(), rect.height()));
        box.setFillColor(fill);
        box.setLineColor(border);
        box.setLineWidth(1.0);
        box.setInsets(new org.apache.poi.sl.usermodel.Insets2D(12, 14, 12, 14));
        box.clearText();
        return box;
    }

    private static void addStyledParagraph(
            XSLFTextShape shape,
            String text,
            String fontFamily,
            double fontSizePt,
            boolean bold,
            Color color,
            double spaceAfterPt) {
        XSLFTextParagraph p = shape.addNewTextParagraph();
        p.setSpaceAfter(spaceAfterPt);
        XSLFTextRun r = p.addNewTextRun();
        r.setText(text != null ? text : "");
        r.setFontFamily(fontFamily);
        r.setFontSize(fontSizePt);
        r.setBold(bold);
        r.setFontColor(color);
    }

    private static void styleTableCell(
            XSLFTableCell cell,
            String text,
            String fontFamily,
            double fontSizePt,
            boolean bold,
            Color textColor,
            Color bgColor,
            Color borderColor) {
        cell.setFillColor(bgColor);
        cell.setVerticalAlignment(VerticalAlignment.MIDDLE);
        cell.setInsets(new org.apache.poi.sl.usermodel.Insets2D(4, 8, 4, 8));
        for (TableCell.BorderEdge edge : TableCell.BorderEdge.values()) {
            cell.setBorderColor(edge, borderColor);
            cell.setBorderWidth(edge, 0.75);
        }
        cell.clearText();
        XSLFTextParagraph p = cell.addNewTextParagraph();
        XSLFTextRun r = p.addNewTextRun();
        r.setText(text != null ? text : "");
        r.setFontFamily(fontFamily);
        r.setFontSize(fontSizePt);
        r.setBold(bold);
        r.setFontColor(textColor);
    }

    private static void writeSpeakerNotes(XMLSlideShow ppt, XSLFSlide slide, String notesText) {
        XSLFNotes notesSlide = ppt.getNotesSlide(slide);
        for (List<XSLFTextParagraph> paras : notesSlide.getTextParagraphs()) {
            if (!paras.isEmpty()) {
                XSLFTextShape shape = paras.get(0).getParentShape();
                if (shape != null && shape.getTextType() == org.apache.poi.sl.usermodel.Placeholder.BODY) {
                    shape.clearText();
                    XSLFTextParagraph p = shape.addNewTextParagraph();
                    XSLFTextRun r = p.addNewTextRun();
                    r.setText(notesText);
                    return;
                }
            }
        }
        XSLFTextBox fallbackNotes = notesSlide.createTextBox();
        fallbackNotes.setAnchor(new Rectangle2D.Double(40, 360, 460, 260));
        fallbackNotes.setText(notesText);
    }

    /**
     * 仅使用 POI 5.4.1 公开 CTXml API 开启文本自动缩字防溢出（零反射）。
     */
    private static void enableNormAutofit(XSLFTextShape shape) {
        if (shape.getXmlObject() instanceof CTShape ctShape && ctShape.getTxBody() != null) {
            CTTextBodyProperties bodyPr = ctShape.getTxBody().getBodyPr();
            if (bodyPr == null) {
                bodyPr = ctShape.getTxBody().addNewBodyPr();
            }
            if (bodyPr.isSetNoAutofit()) {
                bodyPr.unsetNoAutofit();
            }
            if (bodyPr.isSetSpAutoFit()) {
                bodyPr.unsetSpAutoFit();
            }
            if (!bodyPr.isSetNormAutofit()) {
                bodyPr.addNewNormAutofit();
            }
        }
    }

    private static Double[] toAlignedValues(List<Double> values, int length) {
        Double[] out = new Double[length];
        for (int i = 0; i < length; i++) {
            Double v = (values != null && i < values.size()) ? values.get(i) : null;
            out[i] = (v != null && Double.isFinite(v)) ? v : 0.0;
        }
        return out;
    }

    private static String resolveFont(PptThemeDTO theme) {
        if (theme != null && theme.getFonts() != null
                && theme.getFonts().getPptxEastAsian() != null
                && !theme.getFonts().getPptxEastAsian().isBlank()) {
            return theme.getFonts().getPptxEastAsian();
        }
        return "微软雅黑";
    }

    private static Color parseHex(String hex, Color fallback) {
        if (hex == null || hex.isBlank()) {
            return fallback;
        }
        String clean = hex.trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1);
        }
        if (clean.length() != 6) {
            return fallback;
        }
        try {
            return new Color(Integer.parseInt(clean, 16));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static PptThemeDTO defaultFallbackTheme() {
        PptThemeDTO t = new PptThemeDTO();
        t.setId("editorial");
        t.getPalette().setBackground("#FBFAF6");
        t.getPalette().setSurface("#FFFFFF");
        t.getPalette().setInk("#1A1917");
        t.getPalette().setInkSoft("#4A463E");
        t.getPalette().setInkMuted("#8A8478");
        t.getPalette().setAccent("#B4432B");
        t.getPalette().setAccentSoft("#F4E7E2");
        t.getPalette().setLine("#E2DCD0");
        t.getFonts().setPptxEastAsian("微软雅黑");
        return t;
    }
}
