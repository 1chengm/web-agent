package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptExportReportDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.block.PoiRenderHelper;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderContext;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderExecutor;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategy;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ooxml.POIXMLDocumentPart;
import org.apache.poi.sl.usermodel.Insets2D;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.sl.usermodel.TextParagraph;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFChart;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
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

/**
 * 纯 Java Apache POI 5.4.1 原生 PPTX 渲染器（零网络依赖）：
 * 负责整页底色、顶部色带、页眉标题/页码、布局求解与回读质检；
 * 所有具体内容块渲染统一委托 {@link PptBlockRenderExecutor} 按块类型 O(1) 分发。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
@RequiredArgsConstructor
public class PoiPptxRenderer {

    /**
     * 渲染与回读结果包装。
     */
    public record RenderResult(byte[] pptxBytes, PptExportReportDTO report) {
    }

    private static final int PAGE_WIDTH_PT = (int) PptLayoutUtils.SLIDE_WIDTH_PT;
    private static final int PAGE_HEIGHT_PT = (int) PptLayoutUtils.SLIDE_HEIGHT_PT;

    private final PptBlockRenderExecutor blockRenderExecutor;

    /**
     * 将结构化幻灯片列表渲染为原生 {@code .pptx} 字节流并执行回读校验。
     *
     * @param deckTitle         演示文稿标题
     * @param slides            幻灯片结构列表
     * @param theme             主题配色配置
     * @param preResolvedImages 预先并发生成并缓存的配图资产表（key 为 {@code pageIndex:blockId}）
     * @return 渲染结果（含字节流与导出质检报告）
     */
    public RenderResult renderAndVerify(
            String deckTitle,
            List<PptSlideDTO> slides,
            PptThemeDTO theme,
            Map<String, PptImageStrategy.ImageAsset> preResolvedImages) {

        List<PptSlideDTO> safeSlides = slides != null ? slides : Collections.emptyList();
        PptThemeDTO safeTheme = theme != null ? theme : defaultFallbackTheme();
        Map<String, PptImageStrategy.ImageAsset> imageCache =
                preResolvedImages != null ? preResolvedImages : Collections.emptyMap();

        byte[] pptxBytes = renderBytes(deckTitle, safeSlides, safeTheme, imageCache);
        PptExportReportDTO report = verifyByReadback(pptxBytes, safeSlides.size());
        return new RenderResult(pptxBytes, report);
    }

    private byte[] renderBytes(
            String deckTitle,
            List<PptSlideDTO> slides,
            PptThemeDTO theme,
            Map<String, PptImageStrategy.ImageAsset> imageCache) {

        Color bgColor = PoiRenderHelper.parseHex(theme.getPalette().getBackground(), new Color(251, 250, 246));
        Color accentColor = PoiRenderHelper.parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkColor = PoiRenderHelper.parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color mutedColor = PoiRenderHelper.parseHex(theme.getPalette().getInkMuted(), new Color(138, 132, 120));
        Color lineColor = PoiRenderHelper.parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));

        try (XMLSlideShow ppt = new XMLSlideShow();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ppt.setPageSize(new Dimension(PAGE_WIDTH_PT, PAGE_HEIGHT_PT));

            int total = slides.size();
            for (int idx = 0; idx < total; idx++) {
                PptSlideDTO slideDto = slides.get(idx);
                XSLFSlide slide = ppt.createSlide();

                renderSlideChrome(slide, deckTitle, slideDto, idx, total, theme,
                        bgColor, accentColor, inkColor, mutedColor, lineColor);

                Map<String, PptLayoutUtils.RectPt> rects = PptLayoutUtils.solve(slideDto.getLayoutTree());
                if (slideDto.getBlocks() != null) {
                    for (PptBlockDTO block : slideDto.getBlocks()) {
                        if (block == null || block.getId() == null) {
                            continue;
                        }
                        PptLayoutUtils.RectPt rect = rects.get(block.getId());
                        if (rect == null || rect.width() <= 1.0 || rect.height() <= 1.0) {
                            continue;
                        }
                        blockRenderExecutor.render(
                                new PptBlockRenderContext(ppt, slide, slideDto, block, rect, theme, imageCache));
                    }
                }
            }

            ppt.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("原生 PPTX 渲染失败：" + e.getMessage(), e);
        }
    }

    private static void renderSlideChrome(
            XSLFSlide slide,
            String deckTitle,
            PptSlideDTO slideDto,
            int idx,
            int total,
            PptThemeDTO theme,
            Color bgColor,
            Color accentColor,
            Color inkColor,
            Color mutedColor,
            Color lineColor) {

        XSLFAutoShape bgRect = slide.createAutoShape();
        bgRect.setShapeType(ShapeType.RECT);
        bgRect.setAnchor(new Rectangle2D.Double(0, 0, PAGE_WIDTH_PT, PAGE_HEIGHT_PT));
        bgRect.setFillColor(bgColor);
        bgRect.setLineColor(null);

        XSLFAutoShape topBar = slide.createAutoShape();
        topBar.setShapeType(ShapeType.RECT);
        topBar.setAnchor(new Rectangle2D.Double(0, 0, 160.0, 5.0));
        topBar.setFillColor(accentColor);
        topBar.setLineColor(null);

        String pageTitle = (slideDto.getTitle() != null && !slideDto.getTitle().isBlank())
                ? slideDto.getTitle()
                : (deckTitle != null ? deckTitle : "演示文稿");
        XSLFTextBox titleBox = PoiRenderHelper.createCleanTextBox(
                slide, 48.0, 26.0, 770.0, 52.0, new Insets2D(2, 0, 2, 0));
        titleBox.setVerticalAlignment(VerticalAlignment.BOTTOM);
        XSLFTextParagraph tp = titleBox.addNewTextParagraph();
        XSLFTextRun tr = tp.addNewTextRun();
        tr.setText(pageTitle);
        PoiRenderHelper.applyFont(tr, theme, true, 26.0, true, inkColor);
        PoiRenderHelper.applySafeAutofit(titleBox);

        XSLFTextBox pageNumBox = PoiRenderHelper.createCleanTextBox(
                slide, 822.0, 42.0, 90.0, 32.0, new Insets2D(2, 0, 2, 0));
        pageNumBox.setVerticalAlignment(VerticalAlignment.BOTTOM);
        XSLFTextParagraph np = pageNumBox.addNewTextParagraph();
        np.setTextAlign(TextParagraph.TextAlign.RIGHT);
        XSLFTextRun nr = np.addNewTextRun();
        int displayPage = slideDto.getPageIndex() > 0 ? slideDto.getPageIndex() : (idx + 1);
        nr.setText(String.format(Locale.ROOT, "%02d / %02d", displayPage, Math.max(1, total)));
        PoiRenderHelper.applyFont(nr, theme, false, 11.5, false, mutedColor);

        XSLFAutoShape divider = slide.createAutoShape();
        divider.setShapeType(ShapeType.RECT);
        divider.setAnchor(new Rectangle2D.Double(48.0, 88.0, 864.0, 1.0));
        divider.setFillColor(lineColor);
        divider.setLineColor(null);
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
