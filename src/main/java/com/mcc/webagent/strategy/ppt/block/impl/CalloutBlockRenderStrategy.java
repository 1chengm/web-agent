package com.mcc.webagent.strategy.ppt.block.impl;

import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.block.PoiRenderHelper;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderContext;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderStrategy;
import org.apache.poi.sl.usermodel.Insets2D;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.util.Set;

/**
 * 重点引言/强调卡片渲染策略（{@code type = "callout" | "quote"}）。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class CalloutBlockRenderStrategy implements PptBlockRenderStrategy {

    @Override
    public Set<String> supportedTypes() {
        return Set.of("callout", "quote");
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

        PoiRenderHelper.drawRoundedCard(ctx.slide(), rect, surfaceColor, borderColor, PoiRenderHelper.resolveRadiusPt(theme));

        double pad = 16.0;
        double barTop = rect.y() + pad;
        double barHeight = Math.max(24.0, rect.height() - pad * 2.0);
        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            XSLFTextBox titleBox = PoiRenderHelper.createCleanTextBox(
                    ctx.slide(), rect.x() + pad, rect.y() + 14.0, Math.max(20.0, rect.width() - pad * 2.0), 26.0,
                    new Insets2D(0, 0, 0, 0));
            PoiRenderHelper.addStyledParagraph(titleBox, block.getTitle().trim(), theme, true, 15.5, true, inkColor, 0.0, 125.0);
            barTop = rect.y() + 46.0;
            barHeight = Math.max(24.0, rect.height() - 62.0);
        }

        XSLFAutoShape leftBar = ctx.slide().createAutoShape();
        leftBar.setShapeType(ShapeType.RECT);
        leftBar.setAnchor(new Rectangle2D.Double(rect.x() + pad, barTop, 3.5, barHeight));
        leftBar.setFillColor(accent);
        leftBar.setLineColor(null);

        XSLFTextBox textBox = PoiRenderHelper.createCleanTextBox(
                ctx.slide(),
                rect.x() + pad + 14.0,
                barTop,
                Math.max(24.0, rect.width() - pad * 2.0 - 14.0),
                barHeight,
                new Insets2D(2, 0, 2, 0));
        textBox.setVerticalAlignment(VerticalAlignment.MIDDLE);
        String text = block.getText() != null ? block.getText().trim() : "";
        boolean added = false;
        if (!text.isBlank()) {
            PoiRenderHelper.addStyledParagraph(textBox, text, theme, true, 15.5, false, inkColor, 2.0, 145.0);
            added = true;
        }
        PoiRenderHelper.ensureAtLeastOneParagraph(textBox, added, theme, inkColor);
        PoiRenderHelper.applySafeAutofit(textBox);
    }
}
