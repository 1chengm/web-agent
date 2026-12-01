package com.mcc.webagent.strategy.ppt.block;

import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import org.apache.poi.common.usermodel.fonts.FontGroup;
import org.apache.poi.sl.usermodel.Insets2D;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.sl.usermodel.TextShape;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.openxmlformats.schemas.drawingml.x2006.main.CTGeomGuide;
import org.openxmlformats.schemas.drawingml.x2006.main.CTPresetGeometry2D;
import org.openxmlformats.schemas.presentationml.x2006.main.CTShape;

import java.awt.Color;
import java.awt.geom.Rectangle2D;

/**
 * Apache POI 原生 PPTX 共用绘图原语工具类（零 Spring Bean 状态）：
 * 收敛圆角卡片、双字体族绑定、安全自动缩字、主题颜色解析及通用文本卡片渲染，避免各块策略重复代码。
 *
 * @author web-agent
 * @since 2026-12-02
 */
public final class PoiRenderHelper {

    private PoiRenderHelper() {
    }

    /**
     * 绘制圆角卡片底框（仅背景与细边框，与前端 {@code border-radius} 保持比例一致）。
     */
    public static XSLFAutoShape drawRoundedCard(
            XSLFSlide slide, PptLayoutUtils.RectPt rect, Color fill, Color border, double radiusPt) {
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

    /**
     * 渲染通用文本卡片（供 {@code text} 块及空表格/空图表降级共用）。
     */
    public static void renderTextCard(
            XSLFSlide slide, PptBlockDTO block, PptLayoutUtils.RectPt rect, PptThemeDTO theme) {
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

    public static XSLFTextBox createInnerTextBox(
            XSLFSlide slide, PptLayoutUtils.RectPt rect, double padPt) {
        double x = rect.x() + padPt;
        double y = rect.y() + padPt;
        double w = Math.max(20.0, rect.width() - padPt * 2.0);
        double h = Math.max(20.0, rect.height() - padPt * 2.0);
        return createCleanTextBox(slide, x, y, w, h, new Insets2D(0, 0, 0, 0));
    }

    public static XSLFTextBox createCleanTextBox(
            XSLFSlide slide, double x, double y, double w, double h, Insets2D insets) {
        XSLFTextBox box = slide.createTextBox();
        box.setAnchor(new Rectangle2D.Double(x, y, w, h));
        box.setWordWrap(true);
        box.setVerticalAlignment(VerticalAlignment.TOP);
        box.setInsets(insets);
        box.clearText();
        return box;
    }

    public static XSLFTextParagraph addStyledParagraph(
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

    public static void ensureAtLeastOneParagraph(
            XSLFTextShape shape, boolean alreadyAdded, PptThemeDTO theme, Color color) {
        if (!alreadyAdded || shape.getTextParagraphs().isEmpty()) {
            XSLFTextParagraph p = shape.addNewTextParagraph();
            XSLFTextRun r = p.addNewTextRun();
            r.setText(" ");
            applyFont(r, theme, false, 12.0, false, color);
        }
    }

    /**
     * 使用 POI 5.4.1 公开安全 API 开启自动缩字防溢出（严格遵循 OOXML XSD 顺序，零修复警告）。
     */
    public static void applySafeAutofit(XSLFTextShape shape) {
        shape.setTextAutofit(TextShape.TextAutofit.NORMAL);
    }

    /**
     * 显式同时写入 {@link FontGroup#LATIN} 与 {@link FontGroup#EAST_ASIAN}，确保中文标题/正文在 Windows PowerPoint 中准确生效。
     */
    public static void applyFont(
            XSLFTextRun run,
            PptThemeDTO theme,
            boolean displayFont,
            double fontSizePt,
            boolean bold,
            Color color) {
        run.setFontFamily(resolveLatinFont(theme), FontGroup.LATIN);
        run.setFontFamily(resolveEastAsianFont(theme, displayFont), FontGroup.EAST_ASIAN);
        run.setFontSize(fontSizePt);
        run.setBold(bold);
        run.setFontColor(color);
    }

    public static double resolveRadiusPt(PptThemeDTO theme) {
        if (theme != null && theme.getShape() != null && theme.getShape().getRadiusPt() > 0) {
            return theme.getShape().getRadiusPt();
        }
        return 6.0;
    }

    public static Color parseHex(String hex, Color fallback) {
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
}
