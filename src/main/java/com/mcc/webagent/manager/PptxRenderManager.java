package com.mcc.webagent.manager;

import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptExportReportDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.PptImageProvider;
import lombok.RequiredArgsConstructor;
import org.apache.poi.common.usermodel.fonts.FontGroup;
import org.apache.poi.ooxml.POIXMLDocumentPart;
import org.apache.poi.sl.usermodel.Insets2D;
import org.apache.poi.sl.usermodel.PictureData;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.sl.usermodel.TableCell;
import org.apache.poi.sl.usermodel.TextParagraph;
import org.apache.poi.sl.usermodel.TextShape;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.util.Units;
import org.apache.poi.xddf.usermodel.XDDFColor;
import org.apache.poi.xddf.usermodel.XDDFLineProperties;
import org.apache.poi.xddf.usermodel.XDDFShapeProperties;
import org.apache.poi.xddf.usermodel.XDDFSolidFillProperties;
import org.apache.poi.xddf.usermodel.chart.AxisCrossBetween;
import org.apache.poi.xddf.usermodel.chart.AxisCrosses;
import org.apache.poi.xddf.usermodel.chart.AxisPosition;
import org.apache.poi.xddf.usermodel.chart.BarDirection;
import org.apache.poi.xddf.usermodel.chart.BarGrouping;
import org.apache.poi.xddf.usermodel.chart.ChartTypes;
import org.apache.poi.xddf.usermodel.chart.Grouping;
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
import org.openxmlformats.schemas.drawingml.x2006.chart.CTBarChart;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTCatAx;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTChartSpace;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTLineChart;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTPlotArea;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTUnsignedInt;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTValAx;
import org.openxmlformats.schemas.drawingml.x2006.main.CTBlipFillProperties;
import org.openxmlformats.schemas.drawingml.x2006.main.CTGeomGuide;
import org.openxmlformats.schemas.drawingml.x2006.main.CTLineProperties;
import org.openxmlformats.schemas.drawingml.x2006.main.CTPresetGeometry2D;
import org.openxmlformats.schemas.drawingml.x2006.main.CTRelativeRect;
import org.openxmlformats.schemas.drawingml.x2006.main.CTShapeProperties;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTableCell;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTextBody;
import org.openxmlformats.schemas.presentationml.x2006.main.CTPicture;
import org.openxmlformats.schemas.presentationml.x2006.main.CTShape;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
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
 * 纯 Java Apache POI 5.4.1 原生 PPTX 渲染与回读校验器（与前端 {@code PptSlideRenderer.vue} 保持像素级视觉同源）：
 * <ul>
 *   <li>严格 OOXML 合规（Windows PowerPoint 零修复弹窗）：禁用 POI 5.x 损坏的合成 {@code getNotesSlide}、使用公开 {@code TextAutofit.NORMAL}、确保每个 {@code txBody} 至少包含 1 个合法段落、柱状图显式配置 {@code AxisCrossBetween.BETWEEN}</li>
 *   <li>零反射、零 {@code java.awt.Font} 系统字体依赖：全量使用 {@link FontGroup#LATIN} + {@link FontGroup#EAST_ASIAN} 双字体族显式绑定</li>
 *   <li>前后端视觉同源：圆角卡片（{@code ROUND_RECT}）、原生时间线圆圈编号徽章、左侧竖条 Callout 卡片、页眉右上角双位页码与左下角品牌页脚、AI 配图等比居中裁剪嵌入</li>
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
    private static final long SAFE_CAT_AXIS_ID = 10001L;
    private static final long SAFE_VAL_AXIS_ID = 10002L;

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

                // 整页底色矩形（兼容所有桌面版 PowerPoint，不触发主题背景异常）
                XSLFAutoShape bgRect = slide.createAutoShape();
                bgRect.setShapeType(ShapeType.RECT);
                bgRect.setAnchor(new Rectangle2D.Double(0, 0, PAGE_WIDTH_PT, PAGE_HEIGHT_PT));
                bgRect.setFillColor(bgColor);
                bgRect.setLineColor(null);

                // 顶部左侧主题装饰色带（与前端 160x5px 严格对齐）
                XSLFAutoShape topBar = slide.createAutoShape();
                topBar.setShapeType(ShapeType.RECT);
                topBar.setAnchor(new Rectangle2D.Double(0, 0, 160.0, 5.0));
                topBar.setFillColor(accentColor);
                topBar.setLineColor(null);

                // 页眉标题（与前端 left=48, top=24, width=780 对齐，使用 Display 字体）
                String pageTitle = (slideDto.getTitle() != null && !slideDto.getTitle().isBlank())
                        ? slideDto.getTitle()
                        : (deckTitle != null ? deckTitle : "演示文稿");
                XSLFTextBox titleBox = createCleanTextBox(slide, 48.0, 26.0, 770.0, 52.0, new Insets2D(2, 0, 2, 0));
                titleBox.setVerticalAlignment(VerticalAlignment.BOTTOM);
                XSLFTextParagraph tp = titleBox.addNewTextParagraph();
                XSLFTextRun tr = tp.addNewTextRun();
                tr.setText(pageTitle);
                applyFont(tr, theme, true, 26.0, true, inkColor);
                applySafeAutofit(titleBox);

                // 页眉右上角双位页码（如 02 / 20，与前端 PptSlideRenderer 位置一致）
                XSLFTextBox pageNumBox = createCleanTextBox(slide, 822.0, 42.0, 90.0, 32.0, new Insets2D(2, 0, 2, 0));
                pageNumBox.setVerticalAlignment(VerticalAlignment.BOTTOM);
                XSLFTextParagraph np = pageNumBox.addNewTextParagraph();
                np.setTextAlign(TextParagraph.TextAlign.RIGHT);
                XSLFTextRun nr = np.addNewTextRun();
                int displayPage = slideDto.getPageIndex() > 0 ? slideDto.getPageIndex() : (idx + 1);
                nr.setText(String.format(Locale.ROOT, "%02d / %02d", displayPage, Math.max(1, total)));
                applyFont(nr, theme, false, 11.5, false, mutedColor);

                // 标题分隔细线（y=88）
                XSLFAutoShape divider = slide.createAutoShape();
                divider.setShapeType(ShapeType.RECT);
                divider.setAnchor(new Rectangle2D.Double(48.0, 88.0, 864.0, 1.0));
                divider.setFillColor(lineColor);
                divider.setLineColor(null);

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
                        renderBlock(ppt, slide, deckTitle, slideDto, block, rect, theme, imageCache);
                    }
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
            String deckTitle,
            PptSlideDTO slideDto,
            PptBlockDTO block,
            PptLayoutSolverManager.RectPt rect,
            PptThemeDTO theme,
            Map<String, PptImageProvider.ImageAsset> imageCache) {

        String type = block.getType() != null ? block.getType().toLowerCase(Locale.ROOT) : "text";
        switch (type) {
            case "table" -> renderTableBlock(slide, block, rect, theme);
            case "chart" -> renderChartBlock(ppt, slide, block, rect, theme);
            case "image" -> renderImageBlock(ppt, slide, deckTitle, slideDto, block, rect, theme, imageCache);
            case "kpi" -> renderKpiBlock(slide, block, rect, theme);
            case "timeline" -> renderTimelineBlock(slide, block, rect, theme);
            case "bullets" -> renderBulletsBlock(slide, block, rect, theme);
            case "callout", "quote" -> renderCalloutBlock(slide, block, rect, theme);
            default -> renderTextBlock(slide, block, rect, theme);
        }
    }

    private void renderTextBlock(
            XSLFSlide slide, PptBlockDTO block, PptLayoutSolverManager.RectPt rect, PptThemeDTO theme) {
        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color inkColor = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color softColor = parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        drawRoundedCard(slide, rect, surfaceColor, borderColor, resolveRadiusPt(theme));
        XSLFTextBox box = createInnerTextBox(slide, rect, 16.0);
        boolean added = false;
        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            addStyledParagraph(box, block.getTitle().trim(), theme, true, 16.0, true, inkColor, 8.0, 130.0);
            added = true;
        }
        String text = block.getText() != null ? block.getText() : "";
        if (!text.isBlank()) {
            for (String line : text.split("\\R")) {
                if (!line.isBlank()) {
                    addStyledParagraph(box, line.trim(), theme, false, 14.5, false, softColor, 6.0, 145.0);
                    added = true;
                }
            }
        }
        ensureAtLeastOneParagraph(box, added, theme, softColor);
        applySafeAutofit(box);
    }

    private void renderCalloutBlock(
            XSLFSlide slide, PptBlockDTO block, PptLayoutSolverManager.RectPt rect, PptThemeDTO theme) {
        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color accent = parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkColor = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));

        // 与前端 PptSlideRenderer 保持一致：白底圆角卡片 + 左侧 3.5pt 竖直强调色条
        drawRoundedCard(slide, rect, surfaceColor, borderColor, resolveRadiusPt(theme));

        double pad = 16.0;
        double barTop = rect.y() + pad;
        double barHeight = Math.max(24.0, rect.height() - pad * 2.0);
        boolean hasTitle = block.getTitle() != null && !block.getTitle().isBlank();
        if (hasTitle) {
            XSLFTextBox titleBox = createCleanTextBox(
                    slide, rect.x() + pad, rect.y() + 14.0, Math.max(20.0, rect.width() - pad * 2.0), 26.0,
                    new Insets2D(0, 0, 0, 0));
            addStyledParagraph(titleBox, block.getTitle().trim(), theme, true, 15.5, true, inkColor, 0.0, 125.0);
            barTop = rect.y() + 46.0;
            barHeight = Math.max(24.0, rect.height() - 62.0);
        }

        XSLFAutoShape leftBar = slide.createAutoShape();
        leftBar.setShapeType(ShapeType.RECT);
        leftBar.setAnchor(new Rectangle2D.Double(rect.x() + pad, barTop, 3.5, barHeight));
        leftBar.setFillColor(accent);
        leftBar.setLineColor(null);

        XSLFTextBox textBox = createCleanTextBox(
                slide,
                rect.x() + pad + 14.0,
                barTop,
                Math.max(24.0, rect.width() - pad * 2.0 - 14.0),
                barHeight,
                new Insets2D(2, 0, 2, 0));
        textBox.setVerticalAlignment(VerticalAlignment.MIDDLE);
        String text = block.getText() != null ? block.getText().trim() : "";
        boolean added = false;
        if (!text.isBlank()) {
            addStyledParagraph(textBox, text, theme, true, 15.5, false, inkColor, 2.0, 145.0);
            added = true;
        }
        ensureAtLeastOneParagraph(textBox, added, theme, inkColor);
        applySafeAutofit(textBox);
    }

    private void renderKpiBlock(
            XSLFSlide slide, PptBlockDTO block, PptLayoutSolverManager.RectPt rect, PptThemeDTO theme) {
        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color accent = parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color ink = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color muted = parseHex(theme.getPalette().getInkMuted(), new Color(138, 132, 120));

        drawRoundedCard(slide, rect, surfaceColor, borderColor, resolveRadiusPt(theme));
        XSLFTextBox box = createInnerTextBox(slide, rect, 16.0);
        box.setVerticalAlignment(VerticalAlignment.MIDDLE);

        String value = (block.getKpiValue() != null && !block.getKpiValue().isBlank())
                ? block.getKpiValue().trim()
                : (block.getText() != null && !block.getText().isBlank() ? block.getText().trim() : "--");
        XSLFTextParagraph vp = addStyledParagraph(box, value, theme, true, 36.0, true, accent, 6.0, 110.0);
        vp.setTextAlign(TextParagraph.TextAlign.CENTER);

        String label = (block.getKpiLabel() != null && !block.getKpiLabel().isBlank())
                ? block.getKpiLabel().trim()
                : (block.getTitle() != null ? block.getTitle().trim() : "");
        if (!label.isBlank()) {
            XSLFTextParagraph lp = addStyledParagraph(box, label, theme, false, 14.0, true, ink, 4.0, 125.0);
            lp.setTextAlign(TextParagraph.TextAlign.CENTER);
        }
        if (block.getKpiNote() != null && !block.getKpiNote().isBlank()) {
            XSLFTextParagraph np = addStyledParagraph(box, block.getKpiNote().trim(), theme, false, 11.5, false, muted, 0.0, 125.0);
            np.setTextAlign(TextParagraph.TextAlign.CENTER);
        }
        applySafeAutofit(box);
    }

    private void renderBulletsBlock(
            XSLFSlide slide, PptBlockDTO block, PptLayoutSolverManager.RectPt rect, PptThemeDTO theme) {
        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color accent = parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkColor = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color softColor = parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        drawRoundedCard(slide, rect, surfaceColor, borderColor, resolveRadiusPt(theme));
        XSLFTextBox box = createInnerTextBox(slide, rect, 16.0);
        boolean added = false;
        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            addStyledParagraph(box, block.getTitle().trim(), theme, true, 16.0, true, inkColor, 10.0, 130.0);
            added = true;
        }
        List<String> items = block.getItems() != null ? block.getItems() : Collections.emptyList();
        for (String item : items) {
            if (item == null || item.isBlank()) {
                continue;
            }
            XSLFTextParagraph p = box.addNewTextParagraph();
            p.setSpaceAfter(8.0);
            p.setLineSpacing(145.0);
            p.setLeftMargin(14.0);
            p.setIndent(-14.0);

            XSLFTextRun bulletRun = p.addNewTextRun();
            bulletRun.setText("• ");
            applyFont(bulletRun, theme, false, 14.5, true, accent);

            XSLFTextRun textRun = p.addNewTextRun();
            textRun.setText(item.trim());
            applyFont(textRun, theme, false, 14.5, false, softColor);
            added = true;
        }
        ensureAtLeastOneParagraph(box, added, theme, softColor);
        applySafeAutofit(box);
    }

    /**
     * 原生时间线渲染：在圆角卡片内绘制与 Web 预览一致的强调色圆圈编号徽章 + 对齐文字行。
     */
    private void renderTimelineBlock(
            XSLFSlide slide, PptBlockDTO block, PptLayoutSolverManager.RectPt rect, PptThemeDTO theme) {
        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color accent = parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkColor = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color softColor = parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        drawRoundedCard(slide, rect, surfaceColor, borderColor, resolveRadiusPt(theme));
        double pad = 16.0;
        double cursorY = rect.y() + pad;

        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            XSLFTextBox titleBox = createCleanTextBox(
                    slide, rect.x() + pad, cursorY, Math.max(20.0, rect.width() - pad * 2.0), 26.0,
                    new Insets2D(0, 0, 0, 0));
            addStyledParagraph(titleBox, block.getTitle().trim(), theme, true, 16.0, true, inkColor, 0.0, 125.0);
            cursorY += 32.0;
        }

        List<String> validItems = new ArrayList<>();
        if (block.getItems() != null) {
            for (String item : block.getItems()) {
                if (item != null && !item.isBlank()) {
                    validItems.add(item.trim());
                }
            }
        }
        if (validItems.isEmpty()) {
            return;
        }

        double availableH = Math.max(24.0, (rect.y() + rect.height() - pad) - cursorY);
        double rowStep = Math.min(34.0, availableH / validItems.size());
        double badgeSize = Math.min(18.0, Math.max(14.0, rowStep - 8.0));
        double textX = rect.x() + pad + badgeSize + 10.0;
        double textW = Math.max(40.0, rect.width() - pad * 2.0 - badgeSize - 10.0);

        for (int i = 0; i < validItems.size(); i++) {
            double rowY = cursorY + i * rowStep;
            // 原生圆形序号徽章
            XSLFAutoShape circle = slide.createAutoShape();
            circle.setShapeType(ShapeType.ELLIPSE);
            circle.setAnchor(new Rectangle2D.Double(rect.x() + pad, rowY + 3.0, badgeSize, badgeSize));
            circle.setFillColor(accent);
            circle.setLineColor(null);
            circle.setInsets(new Insets2D(0, 0, 0, 0));
            circle.setVerticalAlignment(VerticalAlignment.MIDDLE);
            circle.clearText();
            XSLFTextParagraph bp = circle.addNewTextParagraph();
            bp.setTextAlign(TextParagraph.TextAlign.CENTER);
            XSLFTextRun br = bp.addNewTextRun();
            br.setText(String.valueOf(i + 1));
            applyFont(br, theme, false, 10.0, true, Color.WHITE);

            // 对应文字行
            XSLFTextBox itemBox = createCleanTextBox(
                    slide, textX, rowY, textW, Math.max(20.0, rowStep - 2.0), new Insets2D(1, 0, 1, 0));
            itemBox.setVerticalAlignment(VerticalAlignment.MIDDLE);
            addStyledParagraph(itemBox, validItems.get(i), theme, false, 14.0, false, softColor, 0.0, 130.0);
            applySafeAutofit(itemBox);
        }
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

        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color headerBg = parseHex(theme.getPalette().getAccentSoft(), new Color(244, 231, 226));
        Color altBg = parseHex(theme.getPalette().getBackground(), new Color(251, 250, 246));
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color ink = parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color soft = parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        drawRoundedCard(slide, rect, surfaceColor, borderColor, resolveRadiusPt(theme));
        double pad = 12.0;
        double topOffset = pad;
        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            XSLFTextBox titleBox = createCleanTextBox(
                    slide, rect.x() + pad, rect.y() + pad, Math.max(20.0, rect.width() - pad * 2.0), 24.0,
                    new Insets2D(0, 0, 0, 0));
            addStyledParagraph(titleBox, block.getTitle().trim(), theme, true, 15.0, true, ink, 0.0, 120.0);
            topOffset += 28.0;
        }

        double tableW = Math.max(40.0, rect.width() - pad * 2.0);
        double tableH = Math.max(30.0, rect.height() - topOffset - pad);
        XSLFTable table = slide.createTable();
        double colWidth = tableW / colCount;
        int totalRows = (headers.isEmpty() ? 0 : 1) + rows.size();
        double rowHeight = totalRows > 0 ? Math.min(34.0, Math.max(22.0, tableH / totalRows)) : 28.0;

        if (!headers.isEmpty()) {
            XSLFTableRow hRow = table.addRow();
            hRow.setHeight(rowHeight);
            for (int c = 0; c < colCount; c++) {
                XSLFTableCell cell = hRow.addCell();
                String val = (c < headers.size() && headers.get(c) != null) ? headers.get(c) : "";
                styleTableCell(cell, val, theme, 12.5, true, ink, headerBg, borderColor);
            }
        }

        for (int r = 0; r < rows.size(); r++) {
            List<String> dataRow = rows.get(r);
            XSLFTableRow tRow = table.addRow();
            tRow.setHeight(rowHeight);
            Color rowFill = (r % 2 == 1) ? altBg : surfaceColor;
            for (int c = 0; c < colCount; c++) {
                String val = (dataRow != null && c < dataRow.size() && dataRow.get(c) != null) ? dataRow.get(c) : "";
                XSLFTableCell cell = tRow.addCell();
                styleTableCell(cell, val, theme, 12.0, false, soft, rowFill, borderColor);
            }
        }

        for (int c = 0; c < colCount; c++) {
            table.setColumnWidth(c, colWidth);
        }
        table.setAnchor(new Rectangle2D.Double(rect.x() + pad, rect.y() + topOffset, tableW, tableH));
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

        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        drawRoundedCard(slide, rect, surfaceColor, borderColor, resolveRadiusPt(theme));

        double pad = 10.0;
        XSLFChart chart = ppt.createChart();
        Rectangle2D emuAnchor = new Rectangle2D.Double(
                Units.toEMU(rect.x() + pad),
                Units.toEMU(rect.y() + pad),
                Units.toEMU(Math.max(40.0, rect.width() - pad * 2.0)),
                Units.toEMU(Math.max(40.0, rect.height() - pad * 2.0)));
        slide.addChart(chart, emuAnchor);

        String title = (block.getChartTitle() != null && !block.getChartTitle().isBlank())
                ? block.getChartTitle().trim()
                : (block.getTitle() != null ? block.getTitle().trim() : "");
        if (!title.isBlank()) {
            chart.setTitleText(title);
            chart.setTitleOverlay(false);
        }
        if (seriesList.size() > 1 || "pie".equalsIgnoreCase(block.getChartType())) {
            XDDFChartLegend legend = chart.getOrAddLegend();
            legend.setPosition(LegendPosition.BOTTOM);
        }

        List<String> paletteColors = theme.getPalette().getChartSeries() != null
                ? theme.getPalette().getChartSeries()
                : Collections.emptyList();
        String[] catArray = categories.toArray(new String[0]);
        XDDFCategoryDataSource catData = XDDFDataSourcesFactory.fromArray(catArray);
        String chartType = block.getChartType() != null ? block.getChartType().toLowerCase(Locale.ROOT) : "column";

        if ("pie".equals(chartType)) {
            XDDFPieChartData pieData = (XDDFPieChartData) chart.createData(ChartTypes.PIE, null, null);
            pieData.setVaryColors(true);
            PptBlockDTO.ChartSeries first = seriesList.get(0);
            Double[] vals = toAlignedValues(first.getValues(), catArray.length);
            XDDFNumericalDataSource<Double> valData = XDDFDataSourcesFactory.fromArray(vals);
            XDDFChartData.Series s = pieData.addSeries(catData, valData);
            s.setTitle(safeSeriesName(first.getName(), "数据"), null);
            chart.plot(pieData);
            sanitizeChartXmlForPowerPoint(ppt, chart);
            return;
        }

        XDDFCategoryAxis catAxis = chart.createCategoryAxis(AxisPosition.BOTTOM);
        XDDFValueAxis valAxis = chart.createValueAxis(AxisPosition.LEFT);
        valAxis.setCrosses(AxisCrosses.AUTO_ZERO);

        if ("line".equals(chartType)) {
            XDDFLineChartData lineData = (XDDFLineChartData) chart.createData(ChartTypes.LINE, catAxis, valAxis);
            lineData.setGrouping(Grouping.STANDARD);
            lineData.setVaryColors(false);
            for (int i = 0; i < seriesList.size(); i++) {
                PptBlockDTO.ChartSeries cs = seriesList.get(i);
                XDDFNumericalDataSource<Double> valData =
                        XDDFDataSourcesFactory.fromArray(toAlignedValues(cs.getValues(), catArray.length));
                XDDFChartData.Series s = lineData.addSeries(catData, valData);
                s.setTitle(safeSeriesName(cs.getName(), "系列" + (i + 1)), null);
                applySeriesColor(s, paletteColors, i);
            }
            chart.plot(lineData);
        } else {
            valAxis.setCrossBetween(AxisCrossBetween.BETWEEN);
            XDDFBarChartData barData = (XDDFBarChartData) chart.createData(ChartTypes.BAR, catAxis, valAxis);
            barData.setBarDirection("bar".equals(chartType) ? BarDirection.BAR : BarDirection.COL);
            barData.setBarGrouping(BarGrouping.CLUSTERED);
            barData.setVaryColors(false);
            for (int i = 0; i < seriesList.size(); i++) {
                PptBlockDTO.ChartSeries cs = seriesList.get(i);
                XDDFNumericalDataSource<Double> valData =
                        XDDFDataSourcesFactory.fromArray(toAlignedValues(cs.getValues(), catArray.length));
                XDDFChartData.Series s = barData.addSeries(catData, valData);
                s.setTitle(safeSeriesName(cs.getName(), "系列" + (i + 1)), null);
                applySeriesColor(s, paletteColors, i);
            }
            chart.plot(barData);
        }
        sanitizeChartXmlForPowerPoint(ppt, chart);
    }

    private void renderImageBlock(
            XMLSlideShow ppt,
            XSLFSlide slide,
            String deckTitle,
            PptSlideDTO slideDto,
            PptBlockDTO block,
            PptLayoutSolverManager.RectPt rect,
            PptThemeDTO theme,
            Map<String, PptImageProvider.ImageAsset> imageCache) {

        int pageIndex = slideDto.getPageIndex();
        String cacheKey = pageIndex + ":" + block.getId();
        Optional<PptImageProvider.ImageAsset> resolved = Optional.ofNullable(imageCache.get(cacheKey));
        // 仅在未传入预解析缓存（独立渲染调用）时才触发兜底生图，避免与 executeImagesStage 重复调用生图接口
        if (resolved.isEmpty() && imageCache.isEmpty() && imageProvider != null
                && (block.getImageUrl() == null || block.getImageUrl().isBlank())) {
            PptImageProvider.ImagePromptContext ctx = new PptImageProvider.ImagePromptContext(
                    deckTitle, slideDto.getTitle(), List.of(), block.getImageCaption(), block.getImagePrompt());
            resolved = imageProvider.resolveImageBytes(ctx, theme, rect.width(), rect.height());
        }

        Color surfaceColor = parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));

        if (resolved.isPresent() && resolved.get().bytes() != null && resolved.get().bytes().length > 0) {
            PptImageProvider.ImageAsset asset = resolved.get();
            drawRoundedCard(slide, rect, surfaceColor, borderColor, resolveRadiusPt(theme));
            double pad = 6.0;
            double imgX = rect.x() + pad;
            double imgY = rect.y() + pad;
            double imgW = Math.max(20.0, rect.width() - pad * 2.0);
            double imgH = Math.max(20.0, rect.height() - pad * 2.0);

            PictureData.PictureType picType = detectPictureType(asset.bytes(), asset.contentType());
            XSLFPictureData pd = ppt.addPicture(asset.bytes(), picType);
            XSLFPictureShape pic = slide.createPicture(pd);
            pic.setAnchor(new Rectangle2D.Double(imgX, imgY, imgW, imgH));
            applyCenterCrop(pic, asset.bytes(), imgW, imgH);
            return;
        }

        // 兜底：主题色圆角矢量占位卡片（零损坏 XML）
        Color accentSoft = parseHex(theme.getPalette().getAccentSoft(), new Color(244, 231, 226));
        Color accent = parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkSoft = parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        drawRoundedCard(slide, rect, accentSoft, accent, resolveRadiusPt(theme));
        XSLFTextBox box = createInnerTextBox(slide, rect, 16.0);
        box.setVerticalAlignment(VerticalAlignment.MIDDLE);

        String label = (block.getImageCaption() != null && !block.getImageCaption().isBlank())
                ? block.getImageCaption().trim()
                : ((block.getImagePrompt() != null && !block.getImagePrompt().isBlank())
                        ? block.getImagePrompt().trim()
                        : "视觉配图区域");

        XSLFTextParagraph p1 = addStyledParagraph(box, "配图示意", theme, false, 12.0, true, accent, 6.0, 120.0);
        p1.setTextAlign(TextParagraph.TextAlign.CENTER);
        XSLFTextParagraph p2 = addStyledParagraph(box, label, theme, false, 13.0, false, inkSoft, 0.0, 135.0);
        p2.setTextAlign(TextParagraph.TextAlign.CENTER);
        applySafeAutofit(box);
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

    /**
     * 绘制圆角卡片底框（仅背景与细边框，与前端 {@code border-radius} 保持比例一致）。
     */
    private static XSLFAutoShape drawRoundedCard(
            XSLFSlide slide, PptLayoutSolverManager.RectPt rect, Color fill, Color border, double radiusPt) {
        XSLFAutoShape card = slide.createAutoShape();
        card.setShapeType(radiusPt > 0 ? ShapeType.ROUND_RECT : ShapeType.RECT);
        card.setAnchor(new Rectangle2D.Double(rect.x(), rect.y(), rect.width(), rect.height()));
        card.setFillColor(fill);
        if (border != null) {
            card.setLineColor(border);
            card.setLineWidth(1.0);
        } else {
            card.setLineColor(null);
        }
        if (radiusPt > 0) {
            applyRoundRectRadius(card, rect.width(), rect.height(), radiusPt);
        }
        return card;
    }

    private static void applyRoundRectRadius(XSLFAutoShape shape, double widthPt, double heightPt, double radiusPt) {
        double minDim = Math.min(widthPt, heightPt);
        if (minDim <= 1.0) {
            return;
        }
        int adj = (int) Math.round(Math.min(0.25, Math.max(0.01, radiusPt / minDim)) * 100_000.0);
        if (shape.getXmlObject() instanceof CTShape ctShape && ctShape.getSpPr() != null) {
            CTPresetGeometry2D prst = ctShape.getSpPr().getPrstGeom();
            if (prst != null) {
                var avLst = prst.isSetAvLst() ? prst.getAvLst() : prst.addNewAvLst();
                CTGeomGuide gd = avLst.sizeOfGdArray() > 0 ? avLst.getGdArray(0) : avLst.addNewGd();
                gd.setName("adj");
                gd.setFmla("val " + adj);
            }
        }
    }

    private static XSLFTextBox createInnerTextBox(
            XSLFSlide slide, PptLayoutSolverManager.RectPt rect, double padPt) {
        double x = rect.x() + padPt;
        double y = rect.y() + padPt;
        double w = Math.max(20.0, rect.width() - padPt * 2.0);
        double h = Math.max(20.0, rect.height() - padPt * 2.0);
        return createCleanTextBox(slide, x, y, w, h, new Insets2D(0, 0, 0, 0));
    }

    private static XSLFTextBox createCleanTextBox(
            XSLFSlide slide, double x, double y, double w, double h, Insets2D insets) {
        XSLFTextBox box = slide.createTextBox();
        box.setAnchor(new Rectangle2D.Double(x, y, w, h));
        box.setWordWrap(true);
        box.setVerticalAlignment(VerticalAlignment.TOP);
        box.setInsets(insets);
        box.clearText();
        return box;
    }

    private static XSLFTextParagraph addStyledParagraph(
            XSLFTextShape shape,
            String text,
            PptThemeDTO theme,
            boolean displayFont,
            double fontSizePt,
            boolean bold,
            Color color,
            double spaceAfterPt,
            double lineSpacingPercent) {
        XSLFTextParagraph p = shape.addNewTextParagraph();
        p.setSpaceAfter(spaceAfterPt);
        p.setLineSpacing(lineSpacingPercent);
        XSLFTextRun r = p.addNewTextRun();
        r.setText(text != null ? text : " ");
        applyFont(r, theme, displayFont, fontSizePt, bold, color);
        return p;
    }

    private static void ensureAtLeastOneParagraph(
            XSLFTextShape shape, boolean alreadyAdded, PptThemeDTO theme, Color color) {
        if (!alreadyAdded || shape.getTextParagraphs().isEmpty()) {
            XSLFTextParagraph p = shape.addNewTextParagraph();
            XSLFTextRun r = p.addNewTextRun();
            r.setText(" ");
            applyFont(r, theme, false, 12.0, false, color);
        }
    }

    private static void styleTableCell(
            XSLFTableCell cell,
            String text,
            PptThemeDTO theme,
            double fontSizePt,
            boolean bold,
            Color textColor,
            Color bgColor,
            Color borderColor) {
        cell.setFillColor(bgColor);
        cell.setVerticalAlignment(VerticalAlignment.MIDDLE);
        cell.setInsets(new Insets2D(4, 8, 4, 8));
        for (TableCell.BorderEdge edge : TableCell.BorderEdge.values()) {
            cell.setBorderColor(edge, borderColor);
            cell.setBorderWidth(edge, 0.75);
        }
        cell.clearText();
        XSLFTextParagraph p = cell.addNewTextParagraph();
        XSLFTextRun r = p.addNewTextRun();
        r.setText((text != null && !text.isEmpty()) ? text : " ");
        applyFont(r, theme, false, fontSizePt, bold, textColor);

        // ECMA-376 强约束：<a:tc><a:txBody> 必须包含 <a:bodyPr/>（minOccurs=1），缺失会导致 PowerPoint 弹窗修复
        if (cell.getXmlObject() instanceof CTTableCell ctCell && ctCell.isSetTxBody()) {
            CTTextBody txBody = ctCell.getTxBody();
            if (txBody.getBodyPr() == null) {
                txBody.addNewBodyPr();
            }
            if (!txBody.isSetLstStyle()) {
                txBody.addNewLstStyle();
            }
        }
    }

    /**
     * 使用 POI 5.4.1 公开安全 API 开启自动缩字防溢出（严格遵循 OOXML XSD 顺序，零修复警告）。
     */
    private static void applySafeAutofit(XSLFTextShape shape) {
        shape.setTextAutofit(TextShape.TextAutofit.NORMAL);
    }

    /**
     * 显式同时写入 {@link FontGroup#LATIN} 与 {@link FontGroup#EAST_ASIAN}，确保中文标题/正文在 Windows PowerPoint 中准确生效。
     */
    private static void applyFont(
            XSLFTextRun run,
            PptThemeDTO theme,
            boolean displayFont,
            double fontSizePt,
            boolean bold,
            Color color) {
        String latin = resolveLatinFont(theme);
        String eastAsian = resolveEastAsianFont(theme, displayFont);
        run.setFontFamily(latin, FontGroup.LATIN);
        run.setFontFamily(eastAsian, FontGroup.EAST_ASIAN);
        run.setFontSize(fontSizePt);
        run.setBold(bold);
        run.setFontColor(color);
    }

    private static void applySeriesColor(XDDFChartData.Series series, List<String> colors, int index) {
        if (colors == null || colors.isEmpty()) {
            return;
        }
        Color c = parseHex(colors.get(index % colors.size()), new Color(180, 67, 43));
        byte[] rgb = new byte[]{(byte) c.getRed(), (byte) c.getGreen(), (byte) c.getBlue()};
        XDDFSolidFillProperties fill = new XDDFSolidFillProperties(XDDFColor.from(rgb));
        XDDFShapeProperties props = series.getShapeProperties();
        if (props == null) {
            props = new XDDFShapeProperties();
        }
        props.setFillProperties(fill);
        XDDFLineProperties line = new XDDFLineProperties();
        line.setFillProperties(fill);
        props.setLineProperties(line);
        series.setShapeProperties(props);
    }

    /**
     * 修正 Apache POI {@code XDDFChart} 产出的三项桌面版 PowerPoint 常见修复弹窗隐患：
     * <ol>
     *   <li>将 {@code axId="0"} / {@code crossAx="0"} 替换为严格正整数 ID（{@code 10001} / {@code 10002}）</li>
     *   <li>使用字面量数组数据时移除指向空 Excel 的孤儿 {@code <c:externalData>} 引用</li>
     *   <li>使用强类型公开 API 设置透明图表外框（无非法 XML 字符串强转）</li>
     * </ol>
     */
    private static void sanitizeChartXmlForPowerPoint(XMLSlideShow ppt, XSLFChart chart) {
        CTChartSpace space = chart.getCTChartSpace();
        if (space == null) {
            return;
        }
        // 1. 修正 0 值轴 ID
        if (space.getChart() != null && space.getChart().getPlotArea() != null) {
            CTPlotArea plotArea = space.getChart().getPlotArea();
            for (CTCatAx catAx : plotArea.getCatAxList()) {
                if (catAx.getAxId() != null && catAx.getAxId().getVal() == 0L) {
                    catAx.getAxId().setVal(SAFE_CAT_AXIS_ID);
                }
                if (catAx.getCrossAx() != null && catAx.getCrossAx().getVal() == 1L) {
                    catAx.getCrossAx().setVal(SAFE_VAL_AXIS_ID);
                }
            }
            for (CTValAx valAx : plotArea.getValAxList()) {
                if (valAx.getAxId() != null && valAx.getAxId().getVal() == 1L) {
                    valAx.getAxId().setVal(SAFE_VAL_AXIS_ID);
                }
                if (valAx.getCrossAx() != null && valAx.getCrossAx().getVal() == 0L) {
                    valAx.getCrossAx().setVal(SAFE_CAT_AXIS_ID);
                }
            }
            for (CTBarChart bar : plotArea.getBarChartList()) {
                rewriteAxisIdRefs(bar.getAxIdList());
            }
            for (CTLineChart line : plotArea.getLineChartList()) {
                rewriteAxisIdRefs(line.getAxIdList());
            }
        }

        // 2. 清空 POI 自动创建的空内存工作簿并移除指向空 xlsx 的 externalData 引用（字面量 strLit/numLit 无需外链工作簿）
        chart.setWorkbook(null);
        if (space.isSetExternalData()) {
            space.unsetExternalData();
        }
        for (POIXMLDocumentPart.RelationPart rp : new ArrayList<>(chart.getRelationParts())) {
            POIXMLDocumentPart rel = rp.getDocumentPart();
            String partName = rel != null && rel.getPackagePart() != null
                    ? rel.getPackagePart().getPartName().getName()
                    : "";
            if (partName.endsWith(".xlsx")) {
                chart.getPackagePart().removeRelationship(rp.getRelationship().getId());
                if (ppt != null && ppt.getPackage() != null) {
                    ppt.getPackage().removePart(rel.getPackagePart());
                }
            }
        }

        // 3. 设置透明外框与无描边
        CTShapeProperties spPr = space.isSetSpPr() ? space.getSpPr() : space.addNewSpPr();
        if (!spPr.isSetNoFill()) {
            spPr.addNewNoFill();
        }
        CTLineProperties ln = spPr.isSetLn() ? spPr.getLn() : spPr.addNewLn();
        if (!ln.isSetNoFill()) {
            ln.addNewNoFill();
        }
    }

    private static void rewriteAxisIdRefs(List<CTUnsignedInt> refs) {
        if (refs == null) {
            return;
        }
        for (CTUnsignedInt ref : refs) {
            if (ref.getVal() == 0L) {
                ref.setVal(SAFE_CAT_AXIS_ID);
            } else if (ref.getVal() == 1L) {
                ref.setVal(SAFE_VAL_AXIS_ID);
            }
        }
    }

    private static void applyCenterCrop(XSLFPictureShape pic, byte[] imageBytes, double slotW, double slotH) {
        if (slotW <= 0 || slotH <= 0) {
            return;
        }
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(imageBytes));
            if (img == null || img.getWidth() <= 0 || img.getHeight() <= 0) {
                return;
            }
            if (!(pic.getXmlObject() instanceof CTPicture ctPic) || ctPic.getBlipFill() == null) {
                return;
            }
            CTBlipFillProperties fill = ctPic.getBlipFill();
            double slotRatio = slotW / slotH;
            double imgRatio = img.getWidth() / (double) img.getHeight();
            if (Math.abs(imgRatio - slotRatio) < 0.02) {
                return;
            }
            CTRelativeRect src = fill.isSetSrcRect() ? fill.getSrcRect() : fill.addNewSrcRect();
            if (imgRatio > slotRatio) {
                int crop = (int) Math.round((1.0 - slotRatio / imgRatio) / 2.0 * 100_000.0);
                src.setL(crop);
                src.setR(crop);
            } else {
                int crop = (int) Math.round((1.0 - imgRatio / slotRatio) / 2.0 * 100_000.0);
                src.setT(crop);
                src.setB(crop);
            }
        } catch (Exception ignored) {
            // 读取图片尺寸失败时保持默认填充，不中断渲染
        }
    }

    private static PictureData.PictureType detectPictureType(byte[] bytes, String contentType) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return PictureData.PictureType.JPEG;
        }
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("jpeg")) {
            return PictureData.PictureType.JPEG;
        }
        return PictureData.PictureType.PNG;
    }

    private static String safeSeriesName(String name, String fallback) {
        return (name != null && !name.isBlank()) ? name.trim() : fallback;
    }

    private static Double[] toAlignedValues(List<Double> values, int length) {
        Double[] out = new Double[length];
        for (int i = 0; i < length; i++) {
            Double v = (values != null && i < values.size()) ? values.get(i) : null;
            out[i] = (v != null && Double.isFinite(v)) ? v : 0.0;
        }
        return out;
    }

    private static String resolveLatinFont(PptThemeDTO theme) {
        if (theme != null && theme.getFonts() != null
                && theme.getFonts().getPptxLatin() != null
                && !theme.getFonts().getPptxLatin().isBlank()) {
            return theme.getFonts().getPptxLatin();
        }
        return "Arial";
    }

    private static String resolveEastAsianFont(PptThemeDTO theme, boolean displayFont) {
        if (theme != null && theme.getFonts() != null) {
            if (displayFont
                    && theme.getFonts().getPptxDisplayEastAsian() != null
                    && !theme.getFonts().getPptxDisplayEastAsian().isBlank()) {
                return theme.getFonts().getPptxDisplayEastAsian();
            }
            if (theme.getFonts().getPptxEastAsian() != null
                    && !theme.getFonts().getPptxEastAsian().isBlank()) {
                return theme.getFonts().getPptxEastAsian();
            }
        }
        return "微软雅黑";
    }

    private static double resolveRadiusPt(PptThemeDTO theme) {
        if (theme != null && theme.getShape() != null && theme.getShape().getRadiusPt() > 0) {
            return theme.getShape().getRadiusPt();
        }
        return 6.0;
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
        t.getFonts().setPptxLatin("Georgia");
        t.getFonts().setPptxDisplayEastAsian("宋体");
        t.getFonts().setPptxEastAsian("微软雅黑");
        return t;
    }
}
