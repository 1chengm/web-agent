package com.mcc.webagent.common.util;

import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptFlexNodeDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 零 AWT 依赖的确定性 PPT Flex 布局几何求解与文本溢出质检工具类（960×540pt 16:9 画布）。
 * 与前端 {@code frontend/src/utils/pptFlexSolver.ts} 保持严格同源数学规则，
 * 100% 兼容无系统字体的极简 {@code eclipse-temurin:21-jre} 运行镜像。
 *
 * @author web-agent
 * @since 2026-11-28
 */
public final class PptLayoutUtils {

    public static final double SLIDE_WIDTH_PT = 960.0;
    public static final double SLIDE_HEIGHT_PT = 540.0;

    public static final double CONTENT_X_PT = 48.0;
    public static final double CONTENT_Y_PT = 104.0;
    public static final double CONTENT_W_PT = 864.0;
    public static final double CONTENT_H_PT = 396.0;

    private static final double DEFAULT_GAP_PT = 16.0;
    private static final double BLOCK_INNER_PADDING_X = 14.0;
    private static final double BLOCK_INNER_PADDING_Y = 12.0;
    private static final double CJK_EM_FACTOR = 1.0;
    private static final double LATIN_EM_FACTOR = 0.56;
    private static final double OVERFLOW_TOLERANCE = 1.15;

    private PptLayoutUtils() {
    }

    /**
     * 绝对坐标矩形（pt）。
     */
    public record RectPt(double x, double y, double width, double height) {
    }

    /**
     * 在默认内容安全区（48, 104, 864, 396）内求解 Flex 布局树，输出 {@code blockId -> RectPt}。
     */
    public static Map<String, RectPt> solve(PptFlexNodeDTO root) {
        return solve(root, new RectPt(CONTENT_X_PT, CONTENT_Y_PT, CONTENT_W_PT, CONTENT_H_PT));
    }

    /**
     * 在指定边界矩形内递归求解 Flex 布局树。
     */
    public static Map<String, RectPt> solve(PptFlexNodeDTO root, RectPt bounds) {
        Map<String, RectPt> result = new LinkedHashMap<>();
        if (root == null || bounds == null) {
            return result;
        }
        solveNode(root, bounds, result);
        return result;
    }

    /**
     * 基于确定性 CJK/Latin 字符宽度系数表检查整页是否存在越界或文本溢出，返回问题描述列表（空列表表示质检通过）。
     */
    public static List<String> checkOverflow(PptSlideDTO slide) {
        List<String> issues = new ArrayList<>();
        if (slide == null || slide.getBlocks() == null || slide.getBlocks().isEmpty()) {
            return issues;
        }
        Map<String, RectPt> rects = solve(slide.getLayoutTree());
        for (PptBlockDTO block : slide.getBlocks()) {
            if (block == null || block.getId() == null) {
                continue;
            }
            RectPt rect = rects.get(block.getId());
            if (rect == null) {
                continue;
            }
            if (rect.x() < 0 || rect.y() < 0
                    || rect.x() + rect.width() > SLIDE_WIDTH_PT + 0.5
                    || rect.y() + rect.height() > SLIDE_HEIGHT_PT + 0.5) {
                issues.add("块 " + block.getId() + " 坐标越出 960x540 画布边界");
                continue;
            }
            if (rect.width() < 60.0 || rect.height() < 40.0) {
                issues.add("块 " + block.getId() + " 尺寸过小（" + Math.round(rect.width()) + "x" + Math.round(rect.height()) + "pt）");
                continue;
            }
            String overflow = checkBlockOverflow(block, rect);
            if (overflow != null) {
                issues.add(overflow);
            }
        }
        return issues;
    }

    /**
     * 纯数学估算单段文本在给定可用宽度和字号下的折行后总行数（零 AWT）。
     */
    public static int estimateWrappedLines(String text, double availableWidthPt, double fontSizePt) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double safeWidth = Math.max(fontSizePt * 2.0, availableWidthPt);
        String[] paragraphs = text.split("\\R", -1);
        int totalLines = 0;
        for (String para : paragraphs) {
            if (para.isEmpty()) {
                totalLines += 1;
                continue;
            }
            double currentWidth = 0.0;
            int lines = 1;
            for (int i = 0; i < para.length(); ) {
                int cp = para.codePointAt(i);
                i += Character.charCount(cp);
                double charWidth = fontSizePt * (isWideCjk(cp) ? CJK_EM_FACTOR : LATIN_EM_FACTOR);
                if (currentWidth + charWidth > safeWidth && currentWidth > 0.0) {
                    lines++;
                    currentWidth = charWidth;
                } else {
                    currentWidth += charWidth;
                }
            }
            totalLines += lines;
        }
        return totalLines;
    }

    private static void solveNode(PptFlexNodeDTO node, RectPt box, Map<String, RectPt> out) {
        RectPt inner = applyPadding(box, node.getPaddingPt());
        String type = node.getType() != null ? node.getType().trim().toLowerCase(Locale.ROOT) : "block";
        if ("block".equals(type) || (node.getChildren() == null || node.getChildren().isEmpty())) {
            if (node.getBlockId() != null && !node.getBlockId().isBlank()) {
                out.put(node.getBlockId().trim(), clampToSlide(inner));
            }
            return;
        }

        List<PptFlexNodeDTO> children = node.getChildren();
        int count = children.size();
        double gap = node.getGapPt() != null && node.getGapPt() >= 0.0 ? node.getGapPt() : DEFAULT_GAP_PT;
        double[] weights = resolveWeights(node.getRatios(), count);
        double totalWeight = 0.0;
        for (double w : weights) {
            totalWeight += w;
        }
        if (totalWeight <= 0.0) {
            totalWeight = count;
        }

        boolean isRow = "row".equals(type);
        double totalGap = gap * Math.max(0, count - 1);
        double availablePrimary = Math.max(0.0, (isRow ? inner.width() : inner.height()) - totalGap);
        double cursor = isRow ? inner.x() : inner.y();

        for (int i = 0; i < count; i++) {
            double share = availablePrimary * (weights[i] / totalWeight);
            RectPt childRect = isRow
                    ? new RectPt(cursor, inner.y(), share, inner.height())
                    : new RectPt(inner.x(), cursor, inner.width(), share);
            solveNode(children.get(i), childRect, out);
            cursor += share + gap;
        }
    }

    private static String checkBlockOverflow(PptBlockDTO block, RectPt rect) {
        String type = block.getType() != null ? block.getType().toLowerCase(Locale.ROOT) : "text";
        double innerW = Math.max(40.0, rect.width() - BLOCK_INNER_PADDING_X * 2);
        double innerH = Math.max(24.0, rect.height() - BLOCK_INNER_PADDING_Y * 2);
        double neededH = 0.0;

        if (block.getTitle() != null && !block.getTitle().isBlank()) {
            int titleLines = estimateWrappedLines(block.getTitle(), innerW, 17.0);
            neededH += titleLines * 17.0 * 1.35 + 8.0;
        }

        switch (type) {
            case "bullets", "timeline" -> {
                double fontSize = "timeline".equals(type) ? 13.5 : 14.5;
                List<String> items = block.getItems() != null ? block.getItems() : List.of();
                for (String item : items) {
                    int lines = Math.max(1, estimateWrappedLines(item, innerW - 18.0, fontSize));
                    neededH += lines * fontSize * 1.5 + 6.0;
                }
            }
            case "table" -> {
                int headerRows = (block.getHeaders() != null && !block.getHeaders().isEmpty()) ? 1 : 0;
                int dataRows = block.getRows() != null ? block.getRows().size() : 0;
                neededH += headerRows * 30.0 + dataRows * 26.0;
            }
            case "chart" -> {
                if (rect.width() < 180.0 || rect.height() < 130.0) {
                    return "图表块 " + block.getId() + " 可用区域过小，建议增加图表占位比例";
                }
                return null;
            }
            case "kpi" -> {
                neededH += 44.0 + 24.0;
                if (block.getKpiNote() != null && !block.getKpiNote().isBlank()) {
                    neededH += estimateWrappedLines(block.getKpiNote(), innerW, 12.0) * 18.0;
                }
            }
            case "image" -> {
                if (rect.width() < 100.0 || rect.height() < 80.0) {
                    return "图片块 " + block.getId() + " 可用区域过小";
                }
                return null;
            }
            default -> {
                double fontSize = "callout".equals(type) ? 14.5 : 15.0;
                int lines = estimateWrappedLines(block.getText(), innerW, fontSize);
                neededH += lines * fontSize * 1.55;
            }
        }

        if (neededH > innerH * OVERFLOW_TOLERANCE) {
            return String.format(
                    Locale.ROOT,
                    "块 %s（%s）内容预计高度 %.0fpt 超过容器可用高度 %.0fpt，请精简文案或减少条目",
                    block.getId(), type, neededH, innerH);
        }
        return null;
    }

    private static RectPt applyPadding(RectPt box, Double paddingPt) {
        if (paddingPt == null || paddingPt <= 0.0) {
            return box;
        }
        double pad = Math.min(paddingPt, Math.min(box.width(), box.height()) / 4.0);
        return new RectPt(box.x() + pad, box.y() + pad, box.width() - pad * 2.0, box.height() - pad * 2.0);
    }

    private static RectPt clampToSlide(RectPt r) {
        double x = Math.max(0.0, Math.min(SLIDE_WIDTH_PT, r.x()));
        double y = Math.max(0.0, Math.min(SLIDE_HEIGHT_PT, r.y()));
        double w = Math.max(0.0, Math.min(SLIDE_WIDTH_PT - x, r.width()));
        double h = Math.max(0.0, Math.min(SLIDE_HEIGHT_PT - y, r.height()));
        return new RectPt(x, y, w, h);
    }

    private static double[] resolveWeights(List<Double> ratios, int count) {
        double[] weights = new double[count];
        for (int i = 0; i < count; i++) {
            Double v = (ratios != null && i < ratios.size()) ? ratios.get(i) : null;
            weights[i] = (v != null && v > 0.0 && Double.isFinite(v)) ? v : 1.0;
        }
        return weights;
    }

    private static boolean isWideCjk(int cp) {
        return cp >= 0x2E80 && cp <= 0x9FFF
                || cp >= 0xF900 && cp <= 0xFAFF
                || cp >= 0xFF00 && cp <= 0xFFEF
                || cp >= 0x3000 && cp <= 0x303F;
    }
}
