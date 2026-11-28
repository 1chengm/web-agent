package com.mcc.webagent.manager;

import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.model.dto.PptSourceSectionDTO;
import com.mcc.webagent.model.po.ArtifactPO;
import lombok.RequiredArgsConstructor;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 参考文档附件解析管理器：
 * 严格校验 {@code artifact.userId == currentUserId}、{@code kind == upload} 及会话归属后，
 * 从 MinIO 读取字节并解析 PDF / DOCX / Markdown / TXT 为带 {@code S1:1} 编号的 {@link PptSourceSectionDTO} 列表。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
@RequiredArgsConstructor
public class DocumentIngestManager {

    private static final int MAX_SECTION_CHARS = 1200;
    private static final int MAX_SECTIONS_PER_FILE = 12;
    private static final int MAX_TOTAL_SECTIONS = 30;

    private final ArtifactMapper artifactMapper;
    private final ObjectProvider<ObjectStorageManager> storageManagerProvider;
    private final WebAgentProperties properties;

    /**
     * 校验归属并解析多个上传文档附件为结构化引用段落。
     */
    public List<PptSourceSectionDTO> ingestAttachments(
            Long userId, Long conversationId, List<Long> attachmentIds) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return Collections.emptyList();
        }
        ObjectStorageManager storageManager = storageManagerProvider.getIfAvailable();
        if (storageManager == null) {
            throw BusinessException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
        }

        List<PptSourceSectionDTO> allSections = new ArrayList<>();
        int sourceIndex = 0;
        for (Long artifactId : attachmentIds) {
            if (artifactId == null || artifactId <= 0L) {
                continue;
            }
            ArtifactPO artifact = requireOwnedUploadArtifact(userId, conversationId, artifactId);
            sourceIndex++;

            String bucket = (artifact.getBucket() != null && !artifact.getBucket().isBlank())
                    ? artifact.getBucket()
                    : properties.getMinio().getBucket();
            byte[] bytes = readAllBytes(storageManager, bucket, artifact.getObjectKey());
            String filename = artifact.getFilename() != null ? artifact.getFilename() : "document.txt";
            List<PptSourceSectionDTO> parsed = parseDocumentBytes(artifactId, sourceIndex, filename, bytes);
            for (PptSourceSectionDTO sec : parsed) {
                if (allSections.size() >= MAX_TOTAL_SECTIONS) {
                    return allSections;
                }
                allSections.add(sec);
            }
        }
        return allSections;
    }

    /**
     * 按扩展名分派解析文档字节（同时供单测直接调用）。
     */
    public List<PptSourceSectionDTO> parseDocumentBytes(
            Long artifactId, int sourceIndex, String filename, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return Collections.emptyList();
        }
        String ext = extractExtension(filename);
        return switch (ext) {
            case "pdf" -> parsePdf(artifactId, sourceIndex, filename, bytes);
            case "docx" -> parseDocx(artifactId, sourceIndex, filename, bytes);
            case "md", "markdown" -> parseMarkdown(artifactId, sourceIndex, filename, new String(bytes, StandardCharsets.UTF_8));
            default -> parsePlainText(artifactId, sourceIndex, filename, new String(bytes, StandardCharsets.UTF_8));
        };
    }

    private ArtifactPO requireOwnedUploadArtifact(Long userId, Long conversationId, Long artifactId) {
        ArtifactPO artifact = artifactMapper.selectById(artifactId);
        if (artifact == null) {
            throw BusinessException.notFound("参考文档附件不存在：" + artifactId);
        }
        if (!Objects.equals(userId, artifact.getUserId())) {
            throw BusinessException.forbidden("无权访问他人上传的参考文档：" + artifactId);
        }
        if (!ArtifactKindEnum.UPLOAD.getCode().equals(artifact.getKind())) {
            throw BusinessException.forbidden("仅支持引用用户上传文档附件：" + artifactId);
        }
        if (artifact.getConversationId() != null
                && conversationId != null
                && !Objects.equals(artifact.getConversationId(), conversationId)) {
            throw BusinessException.forbidden("该附件已绑定其他会话，禁止跨会话引用：" + artifactId);
        }
        return artifact;
    }

    private static byte[] readAllBytes(ObjectStorageManager storage, String bucket, String objectKey) {
        try (InputStream in = storage.getObject(bucket, objectKey)) {
            return in.readAllBytes();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "读取参考文档失败：" + e.getMessage(), e);
        }
    }

    private List<PptSourceSectionDTO> parsePdf(Long artifactId, int sourceIndex, String filename, byte[] bytes) {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            String fullText = stripper.getText(doc);
            return splitIntoSections(artifactId, sourceIndex, filename, fullText);
        } catch (Exception e) {
            throw BusinessException.badRequest("PDF 文档解析失败（" + filename + "）：" + e.getMessage());
        }
    }

    private List<PptSourceSectionDTO> parseDocx(Long artifactId, int sourceIndex, String filename, byte[] bytes) {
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

    private List<PptSourceSectionDTO> parseMarkdown(Long artifactId, int sourceIndex, String filename, String text) {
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
                if (buf.length() > 0 && sections.size() < MAX_SECTIONS_PER_FILE) {
                    idx++;
                    sections.add(new PptSourceSectionDTO(
                            artifactId, filename, "S" + sourceIndex + ":" + idx,
                            currentHeading, truncate(buf.toString().trim(), MAX_SECTION_CHARS)));
                    buf.setLength(0);
                }
                currentHeading = trimmed.replaceFirst("^#+\\s*", "").trim();
            } else if (!trimmed.isEmpty()) {
                if (buf.length() > 0) {
                    buf.append('\n');
                }
                buf.append(trimmed);
            }
        }
        if (buf.length() > 0 && sections.size() < MAX_SECTIONS_PER_FILE) {
            idx++;
            sections.add(new PptSourceSectionDTO(
                    artifactId, filename, "S" + sourceIndex + ":" + idx,
                    currentHeading, truncate(buf.toString().trim(), MAX_SECTION_CHARS)));
        }
        return sections;
    }

    private List<PptSourceSectionDTO> parsePlainText(Long artifactId, int sourceIndex, String filename, String text) {
        return splitIntoSections(artifactId, sourceIndex, filename, text);
    }

    private List<PptSourceSectionDTO> splitIntoSections(Long artifactId, int sourceIndex, String filename, String text) {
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
