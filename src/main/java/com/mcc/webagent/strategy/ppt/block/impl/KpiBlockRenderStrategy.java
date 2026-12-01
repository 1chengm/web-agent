package com.mcc.webagent.strategy.ppt.block.impl;

import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.block.PoiRenderHelper;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderContext;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderStrategy;
import org.apache.poi.sl.usermodel.TextParagraph;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.util.Set;

/**
 * KPI 指标卡片渲染策略（{@code type = "kpi"}）。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class KpiBlockRenderStrategy implements PptBlockRenderStrategy {

    @Override
    public Set<String> supportedTypes() {
        return Set.of("kpi");
    }

    @Override
    public void render(PptBlockRenderContext ctx) {
        PptBlockDTO block = ctx.block();
        PptThemeDTO theme = ctx.theme();

        Color surfaceColor = PoiRenderHelper.parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = PoiRenderHelper.parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color accent = PoiRenderHelper.parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color ink = PoiRenderHelper.parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color muted = PoiRenderHelper.parseHex(theme.getPalette().getInkMuted(), new Color(138, 132, 120));

        PoiRenderHelper.drawRoundedCard(ctx.slide(), ctx.rect(), surfaceColor, borderColor, PoiRenderHelper.resolveRadiusPt(theme));
        XSLFTextBox box = PoiRenderHelper.createInnerTextBox(ctx.slide(), ctx.rect(), 16.0);
        box.setVerticalAlignment(VerticalAlignment.MIDDLE);

        String value = (block.getKpiValue() != null && !block.getKpiValue().isBlank())
                ? block.getKpiValue().trim()
                : (block.getText() != null && !block.getText().isBlank() ? block.getText().trim() : "--");
        XSLFTextParagraph vp = PoiRenderHelper.addStyledParagraph(box, value, theme, true, 36.0, true, accent, 6.0, 110.0);
        vp.setTextAlign(TextParagraph.TextAlign.CENTER);

        String label = (block.getKpiLabel() != null && !block.getKpiLabel().isBlank())
                ? block.getKpiLabel().trim()
                : (block.getTitle() != null ? block.getTitle().trim() : "");
        if (!label.isBlank()) {
            XSLFTextParagraph lp = PoiRenderHelper.addStyledParagraph(box, label, theme, false, 14.0, true, ink, 4.0, 125.0);
            lp.setTextAlign(TextParagraph.TextAlign.CENTER);
        }
        if (block.getKpiNote() != null && !block.getKpiNote().isBlank()) {
            XSLFTextParagraph np = PoiRenderHelper.addStyledParagraph(box, block.getKpiNote().trim(), theme, false, 11.5, false, muted, 0.0, 125.0);
            np.setTextAlign(TextParagraph.TextAlign.CENTER);
        }
        PoiRenderHelper.applySafeAutofit(box);
    }
}
