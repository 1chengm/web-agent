package com.mcc.webagent.common.util;

import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.model.dto.PptSourceSectionDTO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 纯无状态参考文档文本提取与切片工具（支持 PDF / DOCX / Markdown / TXT）：
 * 与对象存储及数据库归属校验解耦，供 {@link com.mcc.webagent.manager.PptDeckManager} 聚合调用。
 *
 * @author web-agent
 * @since 2026-12-06
 */
public final class DocumentTextExtractor {

    public static final int MAX_TOTAL_SECTIONS = 30;
    private static final int MAX_SECTION_CHARS = 1200;
    private static final int MAX_SECTIONS_PER_FILE = 12;

    private DocumentTextExtractor() {
    }

    /**
     * 按文件扩展名分派解析文档字节流，并切分为带 {@code S1:1} 编号的结构化引用段落。
     */
    public static List<PptSourceSectionDTO> extractSections(
            Long artifactId, int sourceIndex, String filename, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return Collections.emptyList();
        }
        String ext = extractExtension(filename);
        return switch (ext) {
            case "pdf" -> parsePdf(artifactId, sourceIndex, filename, bytes);
            case "docx" -> parseDocx(artifactId, sourceIndex, filename, bytes);
            case "md", "markdown" -> parseMarkdown(artifactId, sourceIndex, filename, new String(bytes, StandardCharsets.UTF_8));
            default -> splitIntoSections(artifactId, sourceIndex, filename, new String(bytes, StandardCharsets.UTF_8));
        };
    }

    private static List<PptSourceSectionDTO> parsePdf(Long artifactId, int sourceIndex, String filename, byte[] bytes) {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            return splitIntoSections(artifactId, sourceIndex, filename, stripper.getText(doc));
        } catch (Exception e) {
            throw BusinessException.badRequest("PDF 文档解析失败（" + filename + "）：" + e.getMessage());
        }
    }

    private static List<PptSourceSectionDTO> parseDocx(Long artifactId, int sourceIndex, String filename, byte[] bytes) {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            StringBuilder sb = new StringBuilder();
            for (XWPFParagraph p : doc.getParagraphs()) {
                String text = p.getText();
                if (text != null && !text.isBlank()) {
                    sb.append(text.trim()).append("\n\n");
                }
            }
            for (XWPFTable table : doc.getTables()) {
                for (XWPFTableRow row : table.getRows()) {
                    List<String> cells = new ArrayList<>();
                    for (XWPFTableCell cell : row.getTableCells()) {
                        String t = cell.getText();
                        if (t != null && !t.isBlank()) {
                            cells.add(t.trim());
                        }
                    }
                    if (!cells.isEmpty()) {
                        sb.append(String.join(" | ", cells)).append('\n');
                    }
                }
                sb.append('\n');
            }
            return splitIntoSections(artifactId, sourceIndex, filename, sb.toString());
        } catch (Exception e) {
            throw BusinessException.badRequest("DOCX 文档解析失败（" + filename + "）：" + e.getMessage());
        }
    }

    private static List<PptSourceSectionDTO> parseMarkdown(Long artifactId, int sourceIndex, String filename, String text) {
        if (text == null || text.isBlank()) {
            return Collections.emptyList();
        }
        String[] lines = text.split("\\R");
        List<PptSourceSectionDTO> sections = new ArrayList<>();
        String currentHeading = filename;
        StringBuilder buf = new StringBuilder();
        int idx = 0;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#")) {
                if (!buf.isEmpty() && sections.size() < MAX_SECTIONS_PER_FILE) {
                    idx++;
                    sections.add(new PptSourceSectionDTO(
                            artifactId, filename, "S" + sourceIndex + ":" + idx,
                            currentHeading, truncate(buf.toString().trim(), MAX_SECTION_CHARS)));
                    buf.setLength(0);
                }
                currentHeading = trimmed.replaceFirst("^#+\\s*", "").trim();
            } else if (!trimmed.isEmpty()) {
                if (!buf.isEmpty()) {
                    buf.append('\n');
                }
                buf.append(trimmed);
            }
        }
        if (!buf.isEmpty() && sections.size() < MAX_SECTIONS_PER_FILE) {
            idx++;
            sections.add(new PptSourceSectionDTO(
                    artifactId, filename, "S" + sourceIndex + ":" + idx,
                    currentHeading, truncate(buf.toString().trim(), MAX_SECTION_CHARS)));
        }
        return sections;
    }

    private static List<PptSourceSectionDTO> splitIntoSections(Long artifactId, int sourceIndex, String filename, String text) {
        if (text == null || text.isBlank()) {
            return Collections.emptyList();
        }
        String normalized = text.replace("\r\n", "\n").trim();
        List<PptSourceSectionDTO> sections = new ArrayList<>();
        int start = 0;
        int idx = 0;
        while (start < normalized.length() && sections.size() < MAX_SECTIONS_PER_FILE) {
            int end = Math.min(normalized.length(), start + MAX_SECTION_CHARS);
            if (end < normalized.length()) {
                int lastNewline = normalized.lastIndexOf('\n', end);
                if (lastNewline > start + 200) {
                    end = lastNewline;
                }
            }
            String chunk = normalized.substring(start, end).trim();
            if (!chunk.isEmpty()) {
                idx++;
                String heading = extractFirstLine(chunk, filename + " #" + idx);
                sections.add(new PptSourceSectionDTO(
                        artifactId, filename, "S" + sourceIndex + ":" + idx, heading, chunk));
            }
            start = Math.max(end + 1, start + 1);
        }
        return sections;
    }

    private static String extractFirstLine(String chunk, String fallback) {
        int nl = chunk.indexOf('\n');
        String first = nl > 0 ? chunk.substring(0, nl).trim() : chunk.trim();
        if (first.isEmpty()) {
            return fallback;
        }
        return first.length() > 48 ? first.substring(0, 48) : first;
    }

    private static String extractExtension(String filename) {
        if (filename == null) {
            return "txt";
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return "txt";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
