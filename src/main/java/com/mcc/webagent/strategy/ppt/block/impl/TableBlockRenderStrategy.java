package com.mcc.webagent.strategy.ppt.block.impl;

import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.block.PoiRenderHelper;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderContext;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderStrategy;
import org.apache.poi.sl.usermodel.Insets2D;
import org.apache.poi.sl.usermodel.TableCell;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTableCell;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTextBody;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * 原生表格块渲染策略（{@code type = "table"}），严格补全 ECMA-376 {@code <a:bodyPr/>} 避免 PowerPoint 弹窗修复。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class TableBlockRenderStrategy implements PptBlockRenderStrategy {

    @Override
    public Set<String> supportedTypes() {
        return Set.of("table");
    }

    @Override
    public void render(PptBlockRenderContext ctx) {
        PptBlockDTO block = ctx.block();
        PptLayoutUtils.RectPt rect = ctx.rect();
        PptThemeDTO theme = ctx.theme();

        List<String> headers = block.getHeaders() != null ? block.getHeaders() : Collections.emptyList();
        List<List<String>> rows = block.getRows() != null ? block.getRows() : Collections.emptyList();
        int colCount = headers.size();
        for (List<String> row : rows) {
            if (row != null) {
                colCount = Math.max(colCount, row.size());
            }
        }
        if (colCount <= 0) {
            PoiRenderHelper.renderTextCard(ctx.slide(), block, rect, theme);
            return;
        }

        Color surfaceColor = PoiRenderHelper.parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color headerBg = PoiRenderHelper.parseHex(theme.getPalette().getAccentSoft(), new Color(244, 231, 226));
        Color altBg = PoiRenderHelper.parseHex(theme.getPalette().getBackground(), new Color(251, 250, 246));
        Color borderColor = PoiRenderHelper.parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        Color ink = PoiRenderHelper.parseHex(theme.getPalette().getInk(), new Color(26, 25, 23));
        Color soft = PoiRenderHelper.parseHex(theme.getPalette().getInkSoft(), new Color(74, 70, 62));

        PoiRenderHelper.drawRoundedCard(ctx.slide(), rect, surfaceColor, borderColor, PoiRenderHelper.resolveRadiusPt(theme));
        double pad = 12.0;
        double topOffset = pad;
        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            XSLFTextBox titleBox = PoiRenderHelper.createCleanTextBox(
                    ctx.slide(), rect.x() + pad, rect.y() + pad, Math.max(20.0, rect.width() - pad * 2.0), 24.0,
                    new Insets2D(0, 0, 0, 0));
            PoiRenderHelper.addStyledParagraph(titleBox, block.getTitle().trim(), theme, true, 15.0, true, ink, 0.0, 120.0);
            topOffset += 28.0;
        }

        double tableW = Math.max(40.0, rect.width() - pad * 2.0);
        double tableH = Math.max(30.0, rect.height() - topOffset - pad);
        XSLFTable table = ctx.slide().createTable();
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
        PoiRenderHelper.applyFont(r, theme, false, fontSizePt, bold, textColor);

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
}
