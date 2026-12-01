package com.mcc.webagent.strategy.ppt.block.impl;

import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.block.PoiRenderHelper;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderContext;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderStrategy;
import org.apache.poi.ooxml.POIXMLDocumentPart;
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
import org.apache.poi.xslf.usermodel.XSLFChart;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTBarChart;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTCatAx;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTChartSpace;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTLineChart;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTPlotArea;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTUnsignedInt;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTValAx;
import org.openxmlformats.schemas.drawingml.x2006.main.CTLineProperties;
import org.openxmlformats.schemas.drawingml.x2006.main.CTShapeProperties;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 原生图表块渲染策略（{@code type = "chart"}，支持 {@code bar / column / line / pie}），
 * 并自动修正 POI XDDF 图表轴 ID 与孤儿外部工作簿引用。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class ChartBlockRenderStrategy implements PptBlockRenderStrategy {

    private static final long SAFE_CAT_AXIS_ID = 10001L;
    private static final long SAFE_VAL_AXIS_ID = 10002L;

    @Override
    public Set<String> supportedTypes() {
        return Set.of("chart");
    }

    @Override
    public void render(PptBlockRenderContext ctx) {
        PptBlockDTO block = ctx.block();
        PptLayoutUtils.RectPt rect = ctx.rect();
        PptThemeDTO theme = ctx.theme();

        List<String> categories = block.getCategories() != null ? block.getCategories() : Collections.emptyList();
        List<PptBlockDTO.ChartSeries> seriesList = block.getSeries() != null ? block.getSeries() : Collections.emptyList();
        if (categories.isEmpty() || seriesList.isEmpty()) {
            PoiRenderHelper.renderTextCard(ctx.slide(), block, rect, theme);
            return;
        }

        Color surfaceColor = PoiRenderHelper.parseHex(theme.getPalette().getSurface(), Color.WHITE);
        Color borderColor = PoiRenderHelper.parseHex(theme.getPalette().getLine(), new Color(226, 220, 208));
        PoiRenderHelper.drawRoundedCard(ctx.slide(), rect, surfaceColor, borderColor, PoiRenderHelper.resolveRadiusPt(theme));

        double pad = 10.0;
        XSLFChart chart = ctx.ppt().createChart();
        Rectangle2D emuAnchor = new Rectangle2D.Double(
                Units.toEMU(rect.x() + pad),
                Units.toEMU(rect.y() + pad),
                Units.toEMU(Math.max(40.0, rect.width() - pad * 2.0)),
                Units.toEMU(Math.max(40.0, rect.height() - pad * 2.0)));
        ctx.slide().addChart(chart, emuAnchor);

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
            sanitizeChartXmlForPowerPoint(ctx.ppt(), chart);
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
        sanitizeChartXmlForPowerPoint(ctx.ppt(), chart);
    }

    private static void applySeriesColor(XDDFChartData.Series series, List<String> colors, int index) {
        if (colors == null || colors.isEmpty()) {
            return;
        }
        Color c = PoiRenderHelper.parseHex(colors.get(index % colors.size()), new Color(180, 67, 43));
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

    private static void sanitizeChartXmlForPowerPoint(XMLSlideShow ppt, XSLFChart chart) {
        CTChartSpace space = chart.getCTChartSpace();
        if (space == null) {
            return;
        }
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
}
