package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.vo.ArtifactUploadVO;
import com.mcc.webagent.model.vo.FileUploadVO;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.service.FileStorageService;
import com.mcc.webagent.service.PptService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ArtifactServiceImplTest {

    private ArtifactMapper artifactMapper;
    private ChatConversationMapper conversationMapper;
    private FileStorageService fileStorageService;
    private PptService pptService;
    private ObjectStorageManager storageManager;
    private ArtifactServiceImpl service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        artifactMapper = Mockito.mock(ArtifactMapper.class);
        conversationMapper = Mockito.mock(ChatConversationMapper.class);
        fileStorageService = Mockito.mock(FileStorageService.class);
        pptService = Mockito.mock(PptService.class);
        storageManager = Mockito.mock(ObjectStorageManager.class);
        ObjectProvider<ObjectStorageManager> provider = Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storageManager);
        service = new ArtifactServiceImpl(
                artifactMapper, conversationMapper, fileStorageService, pptService, provider, new WebAgentProperties());
    }

    @Test
    void uploadAttachmentSupportsNullConversationIdForDraftStateAndPersistsUploadArtifact() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "brief.md", "text/markdown", "# 需求".getBytes(StandardCharsets.UTF_8));
        FileUploadVO uploaded = new FileUploadVO();
        uploaded.setObjectKey("attachments/20261128/abc.md");
        uploaded.setUrl("http://localhost/api/files/view/attachments/20261128/abc.md");
        uploaded.setContentType("text/markdown");
        uploaded.setSize(6L);
        uploaded.setOriginalFilename("brief.md");
        when(fileStorageService.upload(eq("ATTACHMENT"), eq(file))).thenReturn(uploaded);
        doAnswer(inv -> {
            ArtifactPO po = inv.getArgument(0);
            po.setId(501L);
            return 1;
        }).when(artifactMapper).insert(any(ArtifactPO.class));

        ArtifactUploadVO vo = service.uploadAttachment(1L, null, file);
        assertThat(vo.getArtifactId()).isEqualTo(501L);
        assertThat(vo.getFilename()).isEqualTo("brief.md");

        ArgumentCaptor<ArtifactPO> captor = ArgumentCaptor.forClass(ArtifactPO.class);
        verify(artifactMapper).insert(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo(1L);
        assertThat(captor.getValue().getConversationId()).isNull();
        assertThat(captor.getValue().getKind()).isEqualTo(ArtifactKindEnum.UPLOAD.getCode());
        assertThat(captor.getValue().getStatus()).isEqualTo(ArtifactStatusEnum.READY.getDbCode());
    }

    @Test
    void contentAndDownloadEnforceOwnershipAndReturnPptDeckOrBinaryStream() {
        ArtifactPO pptArtifact = new ArtifactPO();
        pptArtifact.setId(700L);
        pptArtifact.setUserId(1L);
        pptArtifact.setKind(ArtifactKindEnum.PPT_FILE.getCode());
        pptArtifact.setStatus(ArtifactStatusEnum.READY.getDbCode());
        pptArtifact.setBucket("web-agent");
        pptArtifact.setObjectKey("ppt/1/10/v1.pptx");
        pptArtifact.setFilename("demo.pptx");
        pptArtifact.setContentType("application/vnd.openxmlformats-officedocument.presentationml.presentation");
        pptArtifact.setSizeBytes(4L);
        when(artifactMapper.selectById(700L)).thenReturn(pptArtifact);

        PptDeckVO deckVO = new PptDeckVO();
        deckVO.setId(10L);
        deckVO.setTitle("演示文稿");
        when(pptService.getDeckByArtifactId(1L, 700L)).thenReturn(deckVO);
        assertThat(service.getArtifactContent(1L, 700L)).isSameAs(deckVO);

        when(storageManager.getObject("web-agent", "ppt/1/10/v1.pptx"))
                .thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3, 4}));
        ArtifactDownloadDTO dl = service.openDownload(1L, 700L);
        assertThat(dl.filename()).isEqualTo("demo.pptx");
        assertThat(dl.sizeBytes()).isEqualTo(4L);

        // 跨用户访问抛 403
        assertThatThrownBy(() -> service.getArtifactContent(2L, 700L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);
        assertThatThrownBy(() -> service.openDownload(2L, 700L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);

        // 上传到他人会话抛 403
        ChatConversationPO othersConv = new ChatConversationPO();
        othersConv.setId(88L);
        othersConv.setUserId(2L);
        othersConv.setDeleted(false);
        when(conversationMapper.selectById(88L)).thenReturn(othersConv);
        assertThatThrownBy(() -> service.uploadAttachment(1L, 88L, new MockMultipartFile("file", "a.md", "text/markdown", "x".getBytes())))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);
    }

    @Test
    void openPublicSignedDownloadOnlyAllowsReadyPptFileArtifacts() {
        ArtifactPO readyPpt = new ArtifactPO();
        readyPpt.setId(710L);
        readyPpt.setKind(ArtifactKindEnum.PPT_FILE.getCode());
        readyPpt.setStatus(ArtifactStatusEnum.READY.getDbCode());
        readyPpt.setBucket("web-agent");
        readyPpt.setObjectKey("ppt/900/12/v1.pptx");
        readyPpt.setFilename("quarterly.pptx");
        readyPpt.setContentType("application/vnd.openxmlformats-officedocument.presentationml.presentation");
        readyPpt.setSizeBytes(4L);
        when(artifactMapper.selectById(710L)).thenReturn(readyPpt);
        when(storageManager.getObject("web-agent", "ppt/900/12/v1.pptx"))
                .thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3, 4}));

        ArtifactDownloadDTO dl = service.openPublicSignedDownload(710L);
        assertThat(dl.filename()).isEqualTo("quarterly.pptx");

        // 严禁放行 upload / site_src / site_dist
        ArtifactPO uploadArtifact = new ArtifactPO();
        uploadArtifact.setId(711L);
        uploadArtifact.setKind(ArtifactKindEnum.UPLOAD.getCode());
        uploadArtifact.setStatus(ArtifactStatusEnum.READY.getDbCode());
        uploadArtifact.setObjectKey("attachments/a.pdf");
        when(artifactMapper.selectById(711L)).thenReturn(uploadArtifact);
        assertThatThrownBy(() -> service.openPublicSignedDownload(711L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);

        ArtifactPO siteSrcArtifact = new ArtifactPO();
        siteSrcArtifact.setId(712L);
        siteSrcArtifact.setKind(ArtifactKindEnum.SITE_SRC.getCode());
        siteSrcArtifact.setStatus(ArtifactStatusEnum.READY.getDbCode());
        siteSrcArtifact.setObjectKey("sites/src.tar.gz");
        when(artifactMapper.selectById(712L)).thenReturn(siteSrcArtifact);
        assertThatThrownBy(() -> service.openPublicSignedDownload(712L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);

        // 严禁放行未就绪的 GENERATING PPT
        ArtifactPO generatingPpt = new ArtifactPO();
        generatingPpt.setId(713L);
        generatingPpt.setKind(ArtifactKindEnum.PPT_FILE.getCode());
        generatingPpt.setStatus(ArtifactStatusEnum.GENERATING.getDbCode());
        when(artifactMapper.selectById(713L)).thenReturn(generatingPpt);
        assertThatThrownBy(() -> service.openPublicSignedDownload(713L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.INVALID_PARAM);
    }
}
