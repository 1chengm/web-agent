package com.mcc.webagent.manager;

import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.DocumentTextExtractor;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.model.dto.PptSourceSectionDTO;
import com.mcc.webagent.model.po.ArtifactPO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

class DocumentIngestManagerTest {

    private ArtifactMapper artifactMapper;
    private ObjectStorageManager storageManager;
    private PptDeckManager pptDeckManager;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        artifactMapper = Mockito.mock(ArtifactMapper.class);
        storageManager = Mockito.mock(ObjectStorageManager.class);
        ObjectProvider<ObjectStorageManager> provider = Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storageManager);
        pptDeckManager = new PptDeckManager(
                Mockito.mock(PptDeckMapper.class), artifactMapper, provider, new WebAgentProperties());
    }

    @Test
    void ingestsOwnedMarkdownDocxAndPdfAttachmentsWithSectionRefs() throws Exception {
        ArtifactPO mdArtifact = buildUploadArtifact(11L, 1L, 100L, "brief.md", "attachments/brief.md");
        when(artifactMapper.selectById(11L)).thenReturn(mdArtifact);
        String md = "# 产品定位\n面向企业团队的对话式 PPT 平台\n## 核心价值\n分钟级出稿且原生可编辑";
        when(storageManager.getObject("web-agent", "attachments/brief.md"))
                .thenReturn(new ByteArrayInputStream(md.getBytes(StandardCharsets.UTF_8)));

        ByteArrayOutputStream docxOut = new ByteArrayOutputStream();
        try (XWPFDocument docx = new XWPFDocument()) {
            docx.createParagraph().createRun().setText("2026 年度财务摘要：营收同比增长 42%");
            docx.write(docxOut);
        }
        ArtifactPO docxArtifact = buildUploadArtifact(12L, 1L, null, "report.docx", "attachments/report.docx");
        when(artifactMapper.selectById(12L)).thenReturn(docxArtifact);
        when(storageManager.getObject("web-agent", "attachments/report.docx"))
                .thenReturn(new ByteArrayInputStream(docxOut.toByteArray()));

        List<PptSourceSectionDTO> sections = pptDeckManager.ingestSourceAttachments(1L, 100L, List.of(11L, 12L));
        assertThat(sections).hasSize(3);
        assertThat(sections.get(0).getSectionRef()).isEqualTo("S1:1");
        assertThat(sections.get(0).getHeading()).isEqualTo("产品定位");
        assertThat(sections.get(1).getSectionRef()).isEqualTo("S1:2");
        assertThat(sections.get(2).getSectionRef()).isEqualTo("S2:1");
        assertThat(sections.get(2).getContent()).contains("42%");

        // 验证空 PDF 页也可由 PDFBox 3.0.5 Loader 安全解析而不抛异常
        ByteArrayOutputStream pdfOut = new ByteArrayOutputStream();
        try (PDDocument pdf = new PDDocument()) {
            pdf.addPage(new PDPage());
            pdf.save(pdfOut);
        }
        assertThat(DocumentTextExtractor.extractSections(13L, 3, "empty.pdf", pdfOut.toByteArray())).isEmpty();
    }

    @Test
    void rejectsOtherUsersOrOtherConversationsUploadAttachmentWith403() {
        ArtifactPO others = buildUploadArtifact(21L, 2L, 100L, "secret.md", "attachments/secret.md");
        when(artifactMapper.selectById(21L)).thenReturn(others);

        assertThatThrownBy(() -> pptDeckManager.ingestSourceAttachments(1L, 100L, List.of(21L)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);

        ArtifactPO boundToOtherConv = buildUploadArtifact(22L, 1L, 200L, "other.md", "attachments/other.md");
        when(artifactMapper.selectById(22L)).thenReturn(boundToOtherConv);

        assertThatThrownBy(() -> pptDeckManager.ingestSourceAttachments(1L, 100L, List.of(22L)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);
    }

    private static ArtifactPO buildUploadArtifact(
            Long id, Long userId, Long convId, String filename, String key) {
        ArtifactPO po = new ArtifactPO();
        po.setId(id);
        po.setUserId(userId);
        po.setConversationId(convId);
        po.setKind(ArtifactKindEnum.UPLOAD.getCode());
        po.setBucket("web-agent");
        po.setObjectKey(key);
        po.setFilename(filename);
        return po;
    }
}
