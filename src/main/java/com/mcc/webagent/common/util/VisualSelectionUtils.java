package com.mcc.webagent.common.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.model.dto.VisualSelectionDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 可视化点选目标清洗、防路径穿越校验与 {@code chat_message.blocks} 紧凑序列化/反序列化纯工具类。
 *
 * @author web-agent
 * @since 2026-11-28
 */
public final class VisualSelectionUtils {

    private static final Logger logger = LoggerFactory.getLogger(VisualSelectionUtils.class);

    public static final int MAX_SELECTIONS = 5;
    private static final int MAX_TEXT_SNIPPET_CHARS = 200;
    private static final int MAX_HTML_SNIPPET_CHARS = 800;
    private static final int MAX_SELECTOR_CHARS = 300;
    private static final int MAX_COMPUTED_STYLES = 12;
    private static final int MAX_STYLE_KEY_CHARS = 64;
    private static final int MAX_STYLE_VALUE_CHARS = 120;

    private VisualSelectionUtils() {
    }

    /**
     * 清洗并限制最多 5 项合法的可视化点选目标。
     */
    public static List<VisualSelectionDTO> sanitize(List<VisualSelectionDTO> raw) {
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
    public static Map<String, Object> toMessageBlock(List<VisualSelectionDTO> selections) {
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
    public static List<VisualSelectionDTO> fromMessageBlocks(
            ObjectMapper jackson2, List<Map<String, Object>> blocks) {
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
                } else if (rawItem instanceof Map<?, ?> map && jackson2 != null) {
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

    public static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s;
        }
        return s.substring(0, maxLen);
    }

    public static String formatLocation(String path, Integer line, Integer col) {
        StringBuilder sb = new StringBuilder(path);
        if (line != null && line > 0) {
            sb.append(':').append(line);
            if (col != null && col > 0) {
                sb.append(':').append(col);
            }
        }
        return sb.toString();
    }

    public static String formatStyles(Map<String, String> styles) {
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
}
