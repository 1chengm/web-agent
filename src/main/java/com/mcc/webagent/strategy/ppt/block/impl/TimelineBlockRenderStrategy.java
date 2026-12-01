package com.mcc.webagent.strategy.ppt.block.impl;

import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.block.PoiRenderHelper;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderContext;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderStrategy;
import org.apache.poi.sl.usermodel.Insets2D;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.sl.usermodel.TextParagraph;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 原生时间线块渲染策略（{@code type = "timeline"}）：
 * 在圆角卡片内绘制强调色圆圈编号徽章与对齐文字行。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class TimelineBlockRenderStrategy implements PptBlockRenderStrategy {

    @Override
    public Set<String> supportedTypes() {
        return Set.of("timeline");
    }

    @Override
    public void render(PptBlockRenderContext ctx) {
        PptBlockDTO block = ctx.block();
        PptLayoutUtils.RectPt rect = ctx.rect();
        PptThemeDTO theme = ctx.theme();

        Color surfaceColor = PoiRenderHelper.parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = PoiRenderHelper.parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color accent = PoiRenderHelper.parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkColor = PoiRenderHelper.parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color softColor = PoiRenderHelper.parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        PoiRenderHelper.drawRoundedCard(ctx.slide(), rect, surfaceColor, borderColor, PoiRenderHelper.resolveRadiusPt(theme));
        double pad = 16.0;
        double cursorY = rect.y() + pad;

        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            XSLFTextBox titleBox = PoiRenderHelper.createCleanTextBox(
                    ctx.slide(), rect.x() + pad, cursorY, Math.max(20.0, rect.width() - pad * 2.0), 26.0,
                    new Insets2D(0, 0, 0, 0));
            PoiRenderHelper.addStyledParagraph(titleBox, block.getTitle().trim(), theme, true, 16.0, true, inkColor, 0.0, 125.0);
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
            XSLFAutoShape circle = ctx.slide().createAutoShape();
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
            PoiRenderHelper.applyFont(br, theme, false, 10.0, true, Color.WHITE);

            XSLFTextBox itemBox = PoiRenderHelper.createCleanTextBox(
                    ctx.slide(), textX, rowY, textW, Math.max(20.0, rowStep - 2.0), new Insets2D(1, 0, 1, 0));
            itemBox.setVerticalAlignment(VerticalAlignment.MIDDLE);
            PoiRenderHelper.addStyledParagraph(itemBox, validItems.get(i), theme, false, 14.0, false, softColor, 0.0, 130.0);
            PoiRenderHelper.applySafeAutofit(itemBox);
        }
    }
}
