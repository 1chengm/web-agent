package com.mcc.webagent.manager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.VisualSelectionDTO;
import com.mcc.webagent.model.param.SiteFileQueryParam;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.model.vo.SiteFileContentVO;
import com.mcc.webagent.model.vo.SiteVO;
import com.mcc.webagent.service.PptService;
import com.mcc.webagent.service.SiteCodeService;
import com.mcc.webagent.service.SiteService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 可视化点选目标清洗、安全源码窗口提取与双画布 Agent 上下文格式化管理器：
 * <ul>
 *   <li>清洗并限流 {@code selections}（最多 5 项、严格截断与路径防穿越校验）</li>
 *   <li>WebApp：经 {@link SiteCodeService#readFile} 安全读取组件 {@code filePath:line} 与父调用点 {@code ownerFilePath:ownerLine}
 *       各 {@code ±15} 行源码窗口，越权/缺失静默降级至 selector/text/computedStyles</li>
 *   <li>PPT：结合 {@link PptService#getByConversation} 补充目标页标题与对应 Block 的当前 JSON 摘要</li>
 *   <li>负责 {@code chat_message.blocks} 中紧凑 {@code selection} 块的序列化与无损还原（供 {@code editLastTurn} 继承）</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
@RequiredArgsConstructor
public class VisualSelectionContextManager {

    private static final Logger logger = LoggerFactory.getLogger(VisualSelectionContextManager.class);

    public static final int MAX_SELECTIONS = 5;
    private static final int MAX_TEXT_SNIPPET_CHARS = 200;
    private static final int MAX_HTML_SNIPPET_CHARS = 800;
    private static final int MAX_SELECTOR_CHARS = 300;
    private static final int MAX_COMPUTED_STYLES = 12;
    private static final int MAX_STYLE_KEY_CHARS = 64;
    private static final int MAX_STYLE_VALUE_CHARS = 120;
    private static final int SOURCE_WINDOW_RADIUS = 15;
    private static final int MAX_PER_ELEMENT_SNIPPET_CHARS = 1_500;
    private static final int MAX_TOTAL_CONTEXT_CHARS = 6_000;

    private final SiteCodeService siteCodeService;
    private final SiteService siteService;
    private final PptService pptService;
    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper jackson2;

    /**
     * 清洗并限制最多 5 项合法的可视化点选目标。
     */
    public List<VisualSelectionDTO> sanitize(List<VisualSelectionDTO> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<VisualSelectionDTO> result = new ArrayList<>(Math.min(raw.size(), MAX_SELECTIONS));
        for (VisualSelectionDTO item : raw) {
            if (item == null) {
                continue;
            }
            String kind = item.getKind() != null ? item.getKind().trim().toLowerCase(Locale.ROOT) : "";
            if (!VisualSelectionDTO.KIND_WEB_ELEMENT.equals(kind)
                    && !VisualSelectionDTO.KIND_PPT_BLOCK.equals(kind)) {
                continue;
            }

            VisualSelectionDTO clean = new VisualSelectionDTO();
            clean.setKind(kind);
            clean.setTextSnippet(truncate(trimToNull(item.getTextSnippet()), MAX_TEXT_SNIPPET_CHARS));

            if (VisualSelectionDTO.KIND_WEB_ELEMENT.equals(kind)) {
                clean.setSiteId(positiveOrNull(item.getSiteId()));
                clean.setVersion(positiveOrNull(item.getVersion()));
                String safePath = sanitizeRelativePath(item.getFilePath());
                clean.setFilePath(safePath);
                if (safePath != null) {
                    clean.setLine(positiveOrNull(item.getLine()));
                    clean.setColumn(positiveOrNull(item.getColumn()));
                }
                String safeOwnerPath = sanitizeRelativePath(item.getOwnerFilePath());
                clean.setOwnerFilePath(safeOwnerPath);
                if (safeOwnerPath != null) {
                    clean.setOwnerLine(positiveOrNull(item.getOwnerLine()));
                    clean.setOwnerColumn(positiveOrNull(item.getOwnerColumn()));
                }
                clean.setTagName(truncate(trimToNull(item.getTagName()), 40));
                clean.setSelector(truncate(trimToNull(item.getSelector()), MAX_SELECTOR_CHARS));
                clean.setHtmlSnippet(truncate(trimToNull(item.getHtmlSnippet()), MAX_HTML_SNIPPET_CHARS));
                clean.setComputedStyles(sanitizeStyles(item.getComputedStyles()));
            } else {
                clean.setDeckId(positiveOrNull(item.getDeckId()));
                clean.setPageIndex(positiveOrNull(item.getPageIndex()));
                clean.setBlockId(truncate(trimToNull(item.getBlockId()), 80));
                clean.setBlockType(truncate(trimToNull(item.getBlockType()), 40));
            }

            result.add(clean);
            if (result.size() >= MAX_SELECTIONS) {
                break;
            }
        }
        return result;
    }

    /**
     * 构造持久化至 {@code chat_message.blocks} 的紧凑 {@code selection} 消息块（去除冗长的 {@code htmlSnippet} / {@code computedStyles}）。
     */
    public Map<String, Object> toMessageBlock(List<VisualSelectionDTO> selections) {
        List<VisualSelectionDTO> sanitized = sanitize(selections);
        if (sanitized.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> compactItems = new ArrayList<>(sanitized.size());
        for (VisualSelectionDTO s : sanitized) {
            Map<String, Object> item = new LinkedHashMap<>(12);
            item.put("kind", s.getKind());
            putIfNotNull(item, "textSnippet", s.getTextSnippet());
            if (VisualSelectionDTO.KIND_WEB_ELEMENT.equals(s.getKind())) {
                putIfNotNull(item, "siteId", s.getSiteId());
                putIfNotNull(item, "version", s.getVersion());
                putIfNotNull(item, "filePath", s.getFilePath());
                putIfNotNull(item, "line", s.getLine());
                putIfNotNull(item, "column", s.getColumn());
                putIfNotNull(item, "ownerFilePath", s.getOwnerFilePath());
                putIfNotNull(item, "ownerLine", s.getOwnerLine());
                putIfNotNull(item, "ownerColumn", s.getOwnerColumn());
                putIfNotNull(item, "tagName", s.getTagName());
                putIfNotNull(item, "selector", s.getSelector());
            } else {
                putIfNotNull(item, "deckId", s.getDeckId());
                putIfNotNull(item, "pageIndex", s.getPageIndex());
                putIfNotNull(item, "blockId", s.getBlockId());
                putIfNotNull(item, "blockType", s.getBlockType());
            }
            compactItems.add(item);
        }

        Map<String, Object> block = new LinkedHashMap<>(4);
        block.put("type", MessageBlockTypeEnum.SELECTION.getCode());
        block.put("items", compactItems);
        return block;
    }

    /**
     * 从历史用户消息的 {@code blocks} 中无损提取 {@code selection} 块并还原为 {@link VisualSelectionDTO} 列表
     * （供 {@code editLastTurn} 自动继承原选中元素）。
     */
    public List<VisualSelectionDTO> fromMessageBlocks(List<Map<String, Object>> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return Collections.emptyList();
        }
        List<VisualSelectionDTO> restored = new ArrayList<>();
        for (Map<String, Object> block : blocks) {
            if (block == null || !MessageBlockTypeEnum.SELECTION.matches(block.get("type"))) {
                continue;
            }
            Object rawItems = block.get("items");
            if (!(rawItems instanceof List<?> list)) {
                continue;
            }
            for (Object rawItem : list) {
                if (rawItem instanceof VisualSelectionDTO dto) {
                    restored.add(dto);
                } else if (rawItem instanceof Map<?, ?> map) {
                    try {
                        VisualSelectionDTO dto = jackson2.convertValue(map, VisualSelectionDTO.class);
                        if (dto != null) {
                            restored.add(dto);
                        }
                    } catch (Exception e) {
                        logger.debug("反序列化历史 selection 条目跳过：{}", e.getMessage());
                    }
                }
            }
        }
        return sanitize(restored);
    }

    /**
     * 为 WebApp 主 Agent 与 Builder Sub-Agent 构建带安全双层源码窗口的 {@code <selected_elements>} 上下文块。
     */
    public String buildWebElementsContext(
            Long userId, Long activeSiteId, List<VisualSelectionDTO> selections) {
        List<VisualSelectionDTO> sanitized = sanitize(selections);
        if (sanitized.isEmpty() || activeSiteId == null) {
            return "";
        }

        List<VisualSelectionDTO> webItems = new ArrayList<>();
        for (VisualSelectionDTO s : sanitized) {
            if (!VisualSelectionDTO.KIND_WEB_ELEMENT.equals(s.getKind())) {
                continue;
            }
            if (s.getSiteId() != null && !Objects.equals(s.getSiteId(), activeSiteId)) {
                logger.debug("跳过跨站点选中元素：selectionSiteId={}, activeSiteId={}", s.getSiteId(), activeSiteId);
                continue;
            }
            webItems.add(s);
        }
        if (webItems.isEmpty()) {
            return "";
        }

        Integer fallbackLatestVersion = resolveLatestSiteVersion(userId, activeSiteId);
        StringBuilder out = new StringBuilder(1024);
        out.append("<selected_elements>\n");
        out.append("用户在当前预览页面中精准点选了以下 ").append(webItems.size()).append(" 个目标元素（请优先针对这些元素做定向修改）：\n");

        for (int i = 0; i < webItems.size(); i++) {
            VisualSelectionDTO sel = webItems.get(i);
            StringBuilder itemBuf = new StringBuilder(512);
            itemBuf.append("\n[#").append(i + 1).append("]");
            if (sel.getTagName() != null) {
                itemBuf.append(" <").append(sel.getTagName()).append(">");
            }
            if (sel.getFilePath() != null) {
                itemBuf.append(" source=").append(formatLocation(sel.getFilePath(), sel.getLine(), sel.getColumn()));
            }
            if (sel.getOwnerFilePath() != null) {
                itemBuf.append(" owner_callsite=")
                        .append(formatLocation(sel.getOwnerFilePath(), sel.getOwnerLine(), sel.getOwnerColumn()));
            }
            itemBuf.append('\n');

            if (sel.getSelector() != null) {
                itemBuf.append("  selector: ").append(sel.getSelector()).append('\n');
            }
            if (sel.getTextSnippet() != null) {
                itemBuf.append("  textSnippet: \"").append(sel.getTextSnippet()).append("\"\n");
            }
            if (sel.getComputedStyles() != null && !sel.getComputedStyles().isEmpty()) {
                itemBuf.append("  computedStyles: ").append(formatStyles(sel.getComputedStyles())).append('\n');
            }

            Integer version = sel.getVersion() != null ? sel.getVersion() : fallbackLatestVersion;
            boolean hasPrimarySnippet = false;
            if (sel.getFilePath() != null && version != null) {
                String snippet = readSafeSourceWindow(userId, activeSiteId, version, sel.getFilePath(), sel.getLine());
                if (snippet != null && !snippet.isBlank()) {
                    hasPrimarySnippet = true;
                    itemBuf.append("  source_window (").append(sel.getFilePath()).append("):\n");
                    itemBuf.append(truncate(snippet, MAX_PER_ELEMENT_SNIPPET_CHARS)).append('\n');
                }
            }

            boolean distinctOwner = sel.getOwnerFilePath() != null
                    && (!Objects.equals(sel.getOwnerFilePath(), sel.getFilePath())
                    || !Objects.equals(sel.getOwnerLine(), sel.getLine()));
            if (distinctOwner && version != null) {
                String ownerSnippet = readSafeSourceWindow(
                        userId, activeSiteId, version, sel.getOwnerFilePath(), sel.getOwnerLine());
                if (ownerSnippet != null && !ownerSnippet.isBlank()) {
                    itemBuf.append("  owner_callsite_window (").append(sel.getOwnerFilePath()).append("):\n");
                    itemBuf.append(truncate(ownerSnippet, MAX_PER_ELEMENT_SNIPPET_CHARS)).append('\n');
                }
            }

            if (!hasPrimarySnippet && sel.getHtmlSnippet() != null) {
                itemBuf.append("  htmlSnippet: ").append(sel.getHtmlSnippet()).append('\n');
            }

            String entry = itemBuf.toString();
            if (out.length() + entry.length() + 24 > MAX_TOTAL_CONTEXT_CHARS) {
                int remaining = Math.max(0, MAX_TOTAL_CONTEXT_CHARS - out.length() - 48);
                if (remaining > 80) {
                    out.append(entry, 0, Math.min(entry.length(), remaining)).append("\n... [上下文已截断]\n");
                }
                break;
            }
            out.append(entry);
        }

        out.append("</selected_elements>");
        return out.toString();
    }

    /**
     * 为 PPT 模式主 Agent 构建带当前块 JSON 摘录的 {@code <selected_ppt_blocks>} 上下文块。
     */
    public String buildPptBlocksContext(
            Long userId, Long conversationId, List<VisualSelectionDTO> selections) {
        List<VisualSelectionDTO> sanitized = sanitize(selections);
        if (sanitized.isEmpty()) {
            return "";
        }

        List<VisualSelectionDTO> pptItems = new ArrayList<>();
        for (VisualSelectionDTO s : sanitized) {
            if (VisualSelectionDTO.KIND_PPT_BLOCK.equals(s.getKind())) {
                pptItems.add(s);
            }
        }
        if (pptItems.isEmpty()) {
            return "";
        }

        PptDeckVO deck = loadCurrentDeckSilently(userId, conversationId);
        StringBuilder out = new StringBuilder(512);
        out.append("<selected_ppt_blocks>\n");
        out.append("用户在 PPT 画布中精准点选了以下 ").append(pptItems.size())
                .append(" 个内容块（请优先调用 edit_ppt_slide 精准修改对应的 pageIndex 与 blockId，保持同页其他未选块稳定）：\n");

        int appended = 0;
        for (int i = 0; i < pptItems.size(); i++) {
            VisualSelectionDTO sel = pptItems.get(i);
            if (deck != null && sel.getDeckId() != null && !Objects.equals(sel.getDeckId(), deck.getId())) {
                continue;
            }
            appended++;
            StringBuilder itemBuf = new StringBuilder(256);
            itemBuf.append("\n[#").append(appended).append("]")
                    .append(" pageIndex=").append(sel.getPageIndex() != null ? sel.getPageIndex() : "unknown")
                    .append(" blockId=").append(sel.getBlockId() != null ? sel.getBlockId() : "unknown");
            if (sel.getBlockType() != null) {
                itemBuf.append(" blockType=").append(sel.getBlockType());
            }
            itemBuf.append('\n');

            if (sel.getTextSnippet() != null) {
                itemBuf.append("  textSnippet: \"").append(sel.getTextSnippet()).append("\"\n");
            }

            if (deck != null && sel.getPageIndex() != null && deck.getSlides() != null) {
                PptSlideDTO matchedSlide = findSlide(deck.getSlides(), sel.getPageIndex());
                if (matchedSlide != null) {
                    itemBuf.append("  slideTitle: \"").append(matchedSlide.getTitle()).append("\"\n");
                    PptBlockDTO matchedBlock = findBlock(matchedSlide.getBlocks(), sel.getBlockId());
                    if (matchedBlock != null) {
                        String blockJson = toJsonSilently(matchedBlock);
                        if (blockJson != null) {
                            itemBuf.append("  currentBlockJson: ")
                                    .append(truncate(blockJson, MAX_PER_ELEMENT_SNIPPET_CHARS))
                                    .append('\n');
                        }
                    }
                }
            }

            String entry = itemBuf.toString();
            if (out.length() + entry.length() + 30 > MAX_TOTAL_CONTEXT_CHARS) {
                break;
            }
            out.append(entry);
        }

        if (appended == 0) {
            return "";
        }
        out.append("</selected_ppt_blocks>");
        return out.toString();
    }

    private String readSafeSourceWindow(
            Long userId, Long siteId, Integer version, String filePath, Integer targetLine) {
        if (siteCodeService == null || userId == null || siteId == null || version == null || filePath == null) {
            return null;
        }
        try {
            SiteFileContentVO file = siteCodeService.readFile(new SiteFileQueryParam(userId, siteId, version, filePath));
            if (file == null || file.getContent() == null || file.getContent().isEmpty()) {
                return null;
            }
            String[] lines = file.getContent().split("\\R", -1);
            if (lines.length == 0) {
                return null;
            }
            int center = (targetLine != null && targetLine >= 1) ? Math.min(targetLine, lines.length) : 1;
            int startLine = Math.max(1, center - SOURCE_WINDOW_RADIUS);
            int endLine = Math.min(lines.length, center + SOURCE_WINDOW_RADIUS);

            StringBuilder sb = new StringBuilder();
            for (int ln = startLine; ln <= endLine; ln++) {
                String marker = (targetLine != null && ln == center) ? ">>> " : "    ";
                sb.append(marker)
                        .append(String.format(Locale.ROOT, "%4d | ", ln))
                        .append(lines[ln - 1])
                        .append('\n');
            }
            return sb.toString().stripTrailing();
        } catch (Exception e) {
            logger.debug("读取源码窗口静默降级，siteId={}, version={}, path={}, err={}",
                    siteId, version, filePath, e.getMessage());
            return null;
        }
    }

    private Integer resolveLatestSiteVersion(Long userId, Long siteId) {
        if (siteService == null || userId == null || siteId == null) {
            return null;
        }
        try {
            SiteVO site = siteService.getSite(userId, siteId);
            if (site == null) {
                return null;
            }
            return site.getPreviewVersion() != null ? site.getPreviewVersion() : site.getCurrentVersion();
        } catch (Exception e) {
            return null;
        }
    }

    private PptDeckVO loadCurrentDeckSilently(Long userId, Long conversationId) {
        if (pptService == null || userId == null || conversationId == null) {
            return null;
        }
        try {
            return pptService.getByConversation(userId, conversationId);
        } catch (Exception e) {
            return null;
        }
    }

    private String toJsonSilently(Object obj) {
        if (obj == null || jackson2 == null) {
            return null;
        }
        try {
            return jackson2.writeValueAsString(obj);
        } catch (Exception e) {
            return null;
        }
    }

    private static PptSlideDTO findSlide(List<PptSlideDTO> slides, int pageIndex) {
        for (PptSlideDTO s : slides) {
            if (s != null && s.getPageIndex() == pageIndex) {
                return s;
            }
        }
        return null;
    }

    private static PptBlockDTO findBlock(List<PptBlockDTO> blocks, String blockId) {
        if (blocks == null || blockId == null) {
            return null;
        }
        for (PptBlockDTO b : blocks) {
            if (b != null && blockId.equals(b.getId())) {
                return b;
            }
        }
        return null;
    }

    private static String sanitizeRelativePath(String rawPath) {
        String trimmed = trimToNull(rawPath);
        if (trimmed == null || trimmed.length() > 260) {
            return null;
        }
        String unix = trimmed.replace('\\', '/');
        if (unix.indexOf('\0') >= 0 || unix.startsWith("/") || unix.contains("..") || unix.contains(":")) {
            return null;
        }
        try {
            String normalized = Path.of(unix).normalize().toString().replace('\\', '/');
            if (normalized.isEmpty() || ".".equals(normalized)
                    || normalized.equals("..") || normalized.startsWith("../") || normalized.startsWith("/")) {
                return null;
            }
            if (normalized.startsWith("./")) {
                normalized = normalized.substring(2);
            }
            return normalized;
        } catch (Exception e) {
            return null;
        }
    }

    private static Map<String, String> sanitizeStyles(Map<String, String> rawStyles) {
        if (rawStyles == null || rawStyles.isEmpty()) {
            return null;
        }
        Map<String, String> clean = new LinkedHashMap<>(Math.min(rawStyles.size(), MAX_COMPUTED_STYLES));
        for (Map.Entry<String, String> entry : rawStyles.entrySet()) {
            String k = truncate(trimToNull(entry.getKey()), MAX_STYLE_KEY_CHARS);
            String v = truncate(trimToNull(entry.getValue()), MAX_STYLE_VALUE_CHARS);
            if (k != null && v != null) {
                clean.put(k, v);
                if (clean.size() >= MAX_COMPUTED_STYLES) {
                    break;
                }
            }
        }
        return clean.isEmpty() ? null : clean;
    }

    private static String formatLocation(String path, Integer line, Integer col) {
        StringBuilder sb = new StringBuilder(path);
        if (line != null && line > 0) {
            sb.append(':').append(line);
            if (col != null && col > 0) {
                sb.append(':').append(col);
            }
        }
        return sb.toString();
    }

    private static String formatStyles(Map<String, String> styles) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : styles.entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(e.getKey()).append(": ").append(e.getValue());
        }
        sb.append('}');
        return sb.toString();
    }

    private static void putIfNotNull(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static Long positiveOrNull(Long v) {
        return (v != null && v > 0L) ? v : null;
    }

    private static Integer positiveOrNull(Integer v) {
        return (v != null && v > 0) ? v : null;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s;
        }
        return s.substring(0, maxLen);
    }
}
