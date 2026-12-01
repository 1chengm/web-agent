package com.mcc.webagent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.util.VisualSelectionUtils;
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
import com.mcc.webagent.service.VisualSelectionService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * {@link VisualSelectionService} 默认实现：
 * 结合 {@link VisualSelectionUtils} 与 {@link SiteCodeService} / {@link SiteService} / {@link PptService}
 * 完成安全双层源码窗口提取与 PPT Block 摘要拼装，消除原 Manager 层反向依赖 Service 层的分层倒置。
 *
 * @author web-agent
 * @since 2026-11-29
 */
@Service
@RequiredArgsConstructor
public class VisualSelectionServiceImpl implements VisualSelectionService {

    private static final Logger logger = LoggerFactory.getLogger(VisualSelectionServiceImpl.class);

    private static final int SOURCE_WINDOW_RADIUS = 15;
    private static final int MAX_PER_ELEMENT_SNIPPET_CHARS = 1_500;
    private static final int MAX_TOTAL_CONTEXT_CHARS = 6_000;

    private final SiteCodeService siteCodeService;
    private final SiteService siteService;
    private final PptService pptService;
    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper jackson2;

    @Override
    public List<VisualSelectionDTO> sanitize(List<VisualSelectionDTO> raw) {
        return VisualSelectionUtils.sanitize(raw);
    }

    @Override
    public Map<String, Object> toMessageBlock(List<VisualSelectionDTO> selections) {
        return VisualSelectionUtils.toMessageBlock(selections);
    }

    @Override
    public List<VisualSelectionDTO> fromMessageBlocks(List<Map<String, Object>> blocks) {
        return VisualSelectionUtils.fromMessageBlocks(jackson2, blocks);
    }

    @Override
    public String buildWebElementsContext(
            Long userId, Long activeSiteId, List<VisualSelectionDTO> selections) {
        List<VisualSelectionDTO> sanitized = VisualSelectionUtils.sanitize(selections);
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
                itemBuf.append(" source=")
                        .append(VisualSelectionUtils.formatLocation(sel.getFilePath(), sel.getLine(), sel.getColumn()));
            }
            if (sel.getOwnerFilePath() != null) {
                itemBuf.append(" owner_callsite=")
                        .append(VisualSelectionUtils.formatLocation(sel.getOwnerFilePath(), sel.getOwnerLine(), sel.getOwnerColumn()));
            }
            itemBuf.append('\n');

            if (sel.getSelector() != null) {
                itemBuf.append("  selector: ").append(sel.getSelector()).append('\n');
            }
            if (sel.getTextSnippet() != null) {
                itemBuf.append("  textSnippet: \"").append(sel.getTextSnippet()).append("\"\n");
            }
            if (sel.getComputedStyles() != null && !sel.getComputedStyles().isEmpty()) {
                itemBuf.append("  computedStyles: ").append(VisualSelectionUtils.formatStyles(sel.getComputedStyles())).append('\n');
            }

            Integer version = sel.getVersion() != null ? sel.getVersion() : fallbackLatestVersion;
            boolean hasPrimarySnippet = false;
            if (sel.getFilePath() != null && version != null) {
                String snippet = readSafeSourceWindow(userId, activeSiteId, version, sel.getFilePath(), sel.getLine());
                if (snippet != null && !snippet.isBlank()) {
                    hasPrimarySnippet = true;
                    itemBuf.append("  source_window (").append(sel.getFilePath()).append("):\n");
                    itemBuf.append(VisualSelectionUtils.truncate(snippet, MAX_PER_ELEMENT_SNIPPET_CHARS)).append('\n');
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
                    itemBuf.append(VisualSelectionUtils.truncate(ownerSnippet, MAX_PER_ELEMENT_SNIPPET_CHARS)).append('\n');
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

    @Override
    public String buildPptBlocksContext(
            Long userId, Long conversationId, List<VisualSelectionDTO> selections) {
        List<VisualSelectionDTO> sanitized = VisualSelectionUtils.sanitize(selections);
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
        for (VisualSelectionDTO sel : pptItems) {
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
                                    .append(VisualSelectionUtils.truncate(blockJson, MAX_PER_ELEMENT_SNIPPET_CHARS))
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
            return pptService.getDeckByConversation(userId, conversationId);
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
}
