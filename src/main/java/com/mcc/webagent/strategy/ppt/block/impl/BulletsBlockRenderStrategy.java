package com.mcc.webagent.strategy.ppt.block.impl;

import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.block.PoiRenderHelper;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderContext;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderStrategy;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * 要点列表块渲染策略（{@code type = "bullets"}）。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class BulletsBlockRenderStrategy implements PptBlockRenderStrategy {

    @Override
    public Set<String> supportedTypes() {
        return Set.of("bullets");
    }

    @Override
    public void render(PptBlockRenderContext ctx) {
        PptBlockDTO block = ctx.block();
        PptThemeDTO theme = ctx.theme();

        Color surfaceColor = PoiRenderHelper.parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = PoiRenderHelper.parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color accent = PoiRenderHelper.parseHex(theme.getPalette().getAccent(), new Color(180, 67, 43));
        Color inkColor = PoiRenderHelper.parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color softColor = PoiRenderHelper.parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        PoiRenderHelper.drawRoundedCard(ctx.slide(), ctx.rect(), surfaceColor, borderColor, PoiRenderHelper.resolveRadiusPt(theme));
        XSLFTextBox box = PoiRenderHelper.createInnerTextBox(ctx.slide(), ctx.rect(), 16.0);
        boolean added = false;
        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            PoiRenderHelper.addStyledParagraph(box, block.getTitle().trim(), theme, true, 16.0, true, inkColor, 10.0, 130.0);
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
            PoiRenderHelper.applyFont(bulletRun, theme, false, 14.5, true, accent);

            XSLFTextRun textRun = p.addNewTextRun();
            textRun.setText(item.trim());
            PoiRenderHelper.applyFont(textRun, theme, false, 14.5, false, softColor);
            added = true;
        }
        PoiRenderHelper.ensureAtLeastOneParagraph(box, added, theme, softColor);
        PoiRenderHelper.applySafeAutofit(box);
    }
}
