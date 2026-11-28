package com.mcc.webagent.manager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptFlexNodeDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * LLM 结构化 JSON 容错清洗与兜底构造器：
 * 剥离 Markdown 代码围栏、截取最外层平衡 JSON、补全 Flex 比例、裁剪超深嵌套、降级未知 Block，
 * 并提供保证通过几何质检的安全 {@code FALLBACK} 单页构造能力。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
public class PptJsonNormalizer {

    private static final int MAX_TREE_DEPTH = 3;
    private static final int MAX_FALLBACK_ITEMS = 5;
    private static final int MAX_FALLBACK_ITEM_CHARS = 48;
    private static final Set<String> KNOWN_BLOCK_TYPES = Set.of(
            "text", "bullets", "kpi", "table", "chart", "image", "callout", "timeline");
    private static final Set<String> KNOWN_CHART_TYPES = Set.of("bar", "column", "line", "pie");

    private final ObjectMapper jackson2;

    public PptJsonNormalizer(@Qualifier("jackson2ObjectMapper") ObjectMapper jackson2) {
        this.jackson2 = jackson2;
    }

    /**
     * 解析并规范化 LLM 输出的结构化大纲 JSON。
     */
    public PptOutlineDTO parseAndNormalizeOutline(String raw, String fallbackTitle, int maxSlides) {
        String json = extractBalancedJsonObject(raw);
        try {
            PptOutlineDTO outline = jackson2.readValue(json, PptOutlineDTO.class);
            if (outline == null) {
                outline = new PptOutlineDTO();
            }
            if (outline.getTitle() == null || outline.getTitle().isBlank()) {
                outline.setTitle(fallbackTitle != null && !fallbackTitle.isBlank() ? fallbackTitle : "演示文稿");
            }
            if (outline.getSlides() == null) {
                outline.setSlides(new ArrayList<>());
            }
            int limit = maxSlides > 0 ? maxSlides : 20;
            if (outline.getSlides().size() > limit) {
                outline.setSlides(new ArrayList<>(outline.getSlides().subList(0, limit)));
            }
            for (int i = 0; i < outline.getSlides().size(); i++) {
                PptOutlineDTO.SlideOutlineItem item = outline.getSlides().get(i);
                item.setPageIndex(i + 1);
                if (item.getTitle() == null || item.getTitle().isBlank()) {
                    item.setTitle("第 " + (i + 1) + " 页");
                }
                if (item.getKeyPoints() == null) {
                    item.setKeyPoints(new ArrayList<>());
                }
                if (item.getSourceRefs() == null) {
                    item.setSourceRefs(new ArrayList<>());
                }
            }
            return outline;
        } catch (Exception e) {
            throw new IllegalArgumentException("无法解析大纲 JSON：" + e.getMessage(), e);
        }
    }

    /**
     * 解析并规范化 LLM 输出的单页幻灯片 JSON。
     */
    public PptSlideDTO parseAndNormalizeSlide(String raw, int expectedPageIndex) {
        String json = extractBalancedJsonObject(raw);
        try {
            PptSlideDTO slide = jackson2.readValue(json, PptSlideDTO.class);
            return normalizeSlide(slide, expectedPageIndex);
        } catch (Exception e) {
            throw new IllegalArgumentException("无法解析单页幻灯片 JSON：" + e.getMessage(), e);
        }
    }

    /**
     * 对已反序列化的单页 DTO 执行规范化（含画布手工修改与 LLM 输出共用）。
     */
    public PptSlideDTO normalizeSlide(PptSlideDTO slide, int expectedPageIndex) {
        if (slide == null) {
            return buildFallbackSlide(expectedPageIndex, "第 " + expectedPageIndex + " 页", List.of());
        }
        if (expectedPageIndex > 0) {
            slide.setPageIndex(expectedPageIndex);
        } else if (slide.getPageIndex() <= 0) {
            slide.setPageIndex(1);
        }
        if (slide.getTitle() == null || slide.getTitle().isBlank()) {
            slide.setTitle("第 " + slide.getPageIndex() + " 页");
        }
        if (slide.getStatus() == null || slide.getStatus().isBlank()
                || PptSlideStatusEnum.PENDING.matches(slide.getStatus())) {
            slide.setStatus(PptSlideStatusEnum.READY.getCode());
        }

        List<PptBlockDTO> normalizedBlocks = normalizeBlocks(slide.getBlocks());
        slide.setBlocks(normalizedBlocks);

        Set<String> validBlockIds = new LinkedHashSet<>();
        for (PptBlockDTO b : normalizedBlocks) {
            validBlockIds.add(b.getId());
        }

        PptFlexNodeDTO normalizedTree = normalizeTree(slide.getLayoutTree(), 0, validBlockIds);
        if (normalizedTree == null) {
            normalizedTree = buildDefaultColumnTree(normalizedBlocks);
        }
        slide.setLayoutTree(normalizedTree);
        return slide;
    }

    /**
     * 构造确定性通过几何质检的安全 {@code FALLBACK} 单页。
     */
    public PptSlideDTO buildFallbackSlide(int pageIndex, String title, List<String> keyPoints) {
        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(Math.max(1, pageIndex));
        String safeTitle = (title == null || title.isBlank()) ? "第 " + slide.getPageIndex() + " 页" : truncate(title.trim(), 36);
        slide.setTitle(safeTitle);
        slide.setStatus(PptSlideStatusEnum.FALLBACK.getCode());
        slide.setSpeakerNotes("本页由系统自动降级为精简安全版式，可在画布微调或通过对话进一步润色。");

        PptBlockDTO block = new PptBlockDTO();
        block.setId("fallback_b1");
        if (keyPoints != null && !keyPoints.isEmpty()) {
            block.setType("bullets");
            block.setTitle("核心要点");
            List<String> safeItems = new ArrayList<>(Math.min(keyPoints.size(), MAX_FALLBACK_ITEMS));
            for (String kp : keyPoints) {
                if (kp != null && !kp.isBlank()) {
                    safeItems.add(truncate(kp.trim(), MAX_FALLBACK_ITEM_CHARS));
                    if (safeItems.size() >= MAX_FALLBACK_ITEMS) {
                        break;
                    }
                }
            }
            if (safeItems.isEmpty()) {
                block.setType("text");
                block.setText(safeTitle);
            } else {
                block.setItems(safeItems);
            }
        } else {
            block.setType("text");
            block.setText(safeTitle);
        }

        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("block");
        root.setBlockId(block.getId());

        slide.setBlocks(List.of(block));
        slide.setLayoutTree(root);
        return slide;
    }

    /**
     * 从可能包含解释文本和 Markdown 代码围栏的原始字符串中提取最外层平衡 JSON 对象。
     */
    public String extractBalancedJsonObject(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("模型返回空内容");
        }
        String cleaned = stripCodeFences(raw.trim());
        int start = cleaned.indexOf('{');
        if (start < 0) {
            throw new IllegalArgumentException("未找到 JSON 对象起始符号 '{'");
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return cleaned.substring(start, i + 1);
                }
            }
        }
        throw new IllegalArgumentException("JSON 对象括号未闭合");
    }

    private static String stripCodeFences(String text) {
        int fenceStart = text.indexOf("```");
        if (fenceStart < 0) {
            return text;
        }
        int lineEnd = text.indexOf('\n', fenceStart + 3);
        if (lineEnd < 0) {
            return text;
        }
        int fenceEnd = text.lastIndexOf("```");
        if (fenceEnd > lineEnd) {
            return text.substring(lineEnd + 1, fenceEnd).trim();
        }
        return text.substring(lineEnd + 1).trim();
    }

    private List<PptBlockDTO> normalizeBlocks(List<PptBlockDTO> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            PptBlockDTO placeholder = new PptBlockDTO();
            placeholder.setId("b1");
            placeholder.setType("text");
            placeholder.setText("");
            return new ArrayList<>(List.of(placeholder));
        }
        List<PptBlockDTO> result = new ArrayList<>(blocks.size());
        Set<String> seenIds = new LinkedHashSet<>();
        for (int i = 0; i < blocks.size(); i++) {
            PptBlockDTO b = blocks.get(i);
            if (b == null) {
                continue;
            }
            String id = (b.getId() == null || b.getId().isBlank()) ? "b" + (i + 1) : b.getId().trim();
            while (seenIds.contains(id)) {
                id = id + "_" + (i + 1);
            }
            seenIds.add(id);
            b.setId(id);

            String type = b.getType() != null ? b.getType().trim().toLowerCase(Locale.ROOT) : "";
            if (!KNOWN_BLOCK_TYPES.contains(type)) {
                type = (b.getItems() != null && !b.getItems().isEmpty()) ? "bullets" : "text";
            }
            b.setType(type);

            if (b.getItems() == null) {
                b.setItems(new ArrayList<>());
            }
            if (b.getHeaders() == null) {
                b.setHeaders(new ArrayList<>());
            }
            if (b.getRows() == null) {
                b.setRows(new ArrayList<>());
            }
            if (b.getCategories() == null) {
                b.setCategories(new ArrayList<>());
            }
            if (b.getSeries() == null) {
                b.setSeries(new ArrayList<>());
            }
            if (b.getSourceRefs() == null) {
                b.setSourceRefs(new ArrayList<>());
            }
            if ("chart".equals(type)) {
                String ct = b.getChartType() != null ? b.getChartType().trim().toLowerCase(Locale.ROOT) : "column";
                b.setChartType(KNOWN_CHART_TYPES.contains(ct) ? ct : "column");
            }
            result.add(b);
        }
        return result;
    }

    private PptFlexNodeDTO normalizeTree(PptFlexNodeDTO node, int depth, Set<String> validBlockIds) {
        if (node == null) {
            return null;
        }
        String type = node.getType() != null ? node.getType().trim().toLowerCase(Locale.ROOT) : "";
        if ("block".equals(type) || (node.getBlockId() != null && !node.getBlockId().isBlank())) {
            String bid = node.getBlockId() != null ? node.getBlockId().trim() : null;
            if (bid == null || !validBlockIds.contains(bid)) {
                return null;
            }
            PptFlexNodeDTO leaf = new PptFlexNodeDTO();
            leaf.setType("block");
            leaf.setBlockId(bid);
            leaf.setPaddingPt(node.getPaddingPt());
            return leaf;
        }

        if (!"row".equals(type) && !"column".equals(type)) {
            type = "column";
        }

        List<PptFlexNodeDTO> rawChildren = node.getChildren();
        if (rawChildren == null || rawChildren.isEmpty()) {
            return null;
        }

        // 裁剪嵌套深度 > MAX_TREE_DEPTH 的子树：扁平提取叶子块
        if (depth >= MAX_TREE_DEPTH) {
            List<String> leafIds = new ArrayList<>();
            collectLeafIds(node, validBlockIds, leafIds);
            if (leafIds.isEmpty()) {
                return null;
            }
            PptFlexNodeDTO leaf = new PptFlexNodeDTO();
            leaf.setType("block");
            leaf.setBlockId(leafIds.get(0));
            return leaf;
        }

        List<PptFlexNodeDTO> validChildren = new ArrayList<>();
        List<Double> rawRatios = node.getRatios();
        List<Double> normalizedRatios = new ArrayList<>();
        for (int i = 0; i < rawChildren.size(); i++) {
            PptFlexNodeDTO normalizedChild = normalizeTree(rawChildren.get(i), depth + 1, validBlockIds);
            if (normalizedChild != null) {
                validChildren.add(normalizedChild);
                double ratio = (rawRatios != null && i < rawRatios.size()
                        && rawRatios.get(i) != null && rawRatios.get(i) > 0.0)
                        ? rawRatios.get(i)
                        : 1.0;
                normalizedRatios.add(ratio);
            }
        }
        if (validChildren.isEmpty()) {
            return null;
        }
        if (validChildren.size() == 1) {
            return validChildren.get(0);
        }

        PptFlexNodeDTO container = new PptFlexNodeDTO();
        container.setType(type);
        container.setGapPt(node.getGapPt() != null && node.getGapPt() >= 0.0 ? node.getGapPt() : 16.0);
        container.setPaddingPt(node.getPaddingPt());
        container.setRatios(normalizedRatios);
        container.setChildren(validChildren);
        return container;
    }

    private static void collectLeafIds(PptFlexNodeDTO node, Set<String> validBlockIds, List<String> out) {
        if (node == null) {
            return;
        }
        if (node.getBlockId() != null && validBlockIds.contains(node.getBlockId().trim())) {
            out.add(node.getBlockId().trim());
            return;
        }
        if (node.getChildren() != null) {
            for (PptFlexNodeDTO child : node.getChildren()) {
                collectLeafIds(child, validBlockIds, out);
            }
        }
    }

    private static PptFlexNodeDTO buildDefaultColumnTree(List<PptBlockDTO> blocks) {
        if (blocks.size() == 1) {
            PptFlexNodeDTO leaf = new PptFlexNodeDTO();
            leaf.setType("block");
            leaf.setBlockId(blocks.get(0).getId());
            return leaf;
        }
        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("column");
        root.setGapPt(14.0);
        List<PptFlexNodeDTO> children = new ArrayList<>(blocks.size());
        List<Double> ratios = new ArrayList<>(blocks.size());
        for (PptBlockDTO b : blocks) {
            PptFlexNodeDTO leaf = new PptFlexNodeDTO();
            leaf.setType("block");
            leaf.setBlockId(b.getId());
            children.add(leaf);
            ratios.add(1.0);
        }
        root.setChildren(children);
        root.setRatios(ratios);
        return root;
    }

    private static String truncate(String s, int maxChars) {
        if (s == null || s.length() <= maxChars) {
            return s;
        }
        return s.substring(0, Math.max(1, maxChars - 1)) + "…";
    }
}
