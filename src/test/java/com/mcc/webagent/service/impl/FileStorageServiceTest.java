package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.FileConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.model.param.UploadBytesParam;
import com.mcc.webagent.model.vo.FileUploadVO;
import com.mcc.webagent.service.FileStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link MinioFileStorageServiceImpl} 场景策略校验、批量上传、流式读取与 URL 拼装单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class FileStorageServiceTest {

    private ObjectStorageManager storageManager;
    private MinioFileStorageServiceImpl service;

    @BeforeEach
    void setUp() {
        storageManager = mock(ObjectStorageManager.class);
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("objectStorageManager", storageManager);

        WebAgentProperties properties = new WebAgentProperties();
        properties.getMinio().setBucket("im-upload");
        properties.getMinio().setEndpoint("http://118.24.57.135:9000");
        properties.getMinio().setPublicBaseUrl("http://8.156.40.181");

        service = new MinioFileStorageServiceImpl(
                beanFactory.getBeanProvider(ObjectStorageManager.class), properties);
    }

    @Test
    void uploadPutsObjectPopulatesOriginalFilenameAndReturnsFullPublicUrl() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "../nested/avatar.png", "image/png", "fake-png".getBytes(StandardCharsets.UTF_8));

        FileUploadVO vo = service.upload("avatars", file);

        assertThat(vo.getObjectKey()).startsWith("avatars/").endsWith(".png");
        assertThat(vo.getUrl()).isEqualTo("http://8.156.40.181/" + vo.getObjectKey());
        assertThat(vo.getContentType()).isEqualTo("image/png");
        assertThat(vo.getSize()).isEqualTo(file.getSize());
        assertThat(vo.getOriginalFilename()).isEqualTo("avatar.png");
        verify(storageManager).ensureBucket("im-upload");
        verify(storageManager).putObject(eq("im-upload"), eq(vo.getObjectKey()),
                any(InputStream.class), anyLong(), eq("image/png"));
    }

    @Test
    void avatarSceneEnforces5MbLimitAndImageOnlyTypes() {
        MockMultipartFile oversizedAvatar = new MockMultipartFile(
                "file", "big.png", "image/png", new byte[(int) (FileConstant.AVATAR_MAX_BYTES + 1)]);
        assertThatThrownBy(() -> service.upload("AVATAR", oversizedAvatar))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FILE_SIZE_EXCEEDED);

        MockMultipartFile nonImage = new MockMultipartFile(
                "file", "note.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.upload("avatars", nonImage))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FILE_TYPE_NOT_SUPPORTED);
    }

    @Test
    void chatImageSceneAllowsUpTo10MbImagesAndRejectsLargerOrNonImage() {
        MockMultipartFile sixMbImage = new MockMultipartFile(
                "file", "photo.webp", "image/webp", new byte[6 * 1024 * 1024]);
        FileUploadVO vo = service.upload("CHAT_IMAGE", sixMbImage);
        assertThat(vo.getObjectKey()).startsWith("chat-images/").endsWith(".webp");
        assertThat(vo.getContentType()).isEqualTo("image/webp");

        MockMultipartFile oversized = new MockMultipartFile(
                "file", "huge.jpg", "image/jpeg", new byte[(int) (FileConstant.DEFAULT_MAX_BYTES + 1)]);
        assertThatThrownBy(() -> service.upload("chat-images", oversized))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FILE_SIZE_EXCEEDED);

        MockMultipartFile pdf = new MockMultipartFile(
                "file", "doc.pdf", "application/pdf", "pdf".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.upload("CHAT_IMAGE", pdf))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FILE_TYPE_NOT_SUPPORTED);
    }

    @Test
    void attachmentSceneAllowsPdfAndMarkdownUpTo20MbAndDisablesInlinePreview() throws Exception {
        MockMultipartFile pdf = new MockMultipartFile(
                "file", "spec.pdf", "application/pdf", "%PDF-1.7".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile md = new MockMultipartFile(
                "file", "readme.md", "text/markdown", "# Hello".getBytes(StandardCharsets.UTF_8));

        FileUploadVO pdfVo = service.upload("ATTACHMENT", pdf);
        FileUploadVO mdVo = service.upload("attachments", md);

        assertThat(pdfVo.getObjectKey()).startsWith("attachments/").endsWith(".pdf");
        assertThat(pdfVo.getContentType()).isEqualTo("application/pdf");
        assertThat(pdfVo.getOriginalFilename()).isEqualTo("spec.pdf");

        assertThat(mdVo.getObjectKey()).startsWith("attachments/").endsWith(".md");
        assertThat(mdVo.getContentType()).isEqualTo("text/markdown");
        assertThat(mdVo.getOriginalFilename()).isEqualTo("readme.md");

        when(storageManager.exists("im-upload", pdfVo.getObjectKey())).thenReturn(true);
        when(storageManager.getObject("im-upload", pdfVo.getObjectKey()))
                .thenReturn(new ByteArrayInputStream("%PDF-1.7".getBytes(StandardCharsets.UTF_8)));

        FileStorageService.StoredFile storedPdf = service.load(pdfVo.getObjectKey());
        assertThat(storedPdf.inlinePreview()).isFalse();
        assertThat(storedPdf.contentType()).isEqualTo("application/pdf");
        assertThat(storedPdf.filename()).endsWith(".pdf");
        try (InputStream stream = storedPdf.stream()) {
            assertThat(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("%PDF-1.7");
        }

        MockMultipartFile oversizedAttachment = new MockMultipartFile(
                "file", "large.pdf", "application/pdf", new byte[(int) (FileConstant.ATTACHMENT_MAX_BYTES + 1)]);
        assertThatThrownBy(() -> service.upload("ATTACHMENT", oversizedAttachment))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FILE_SIZE_EXCEEDED);
    }

    @Test
    void streamingLoadAllowsInlinePreviewForSafeImagesAndRejectsMissingOrUnsafeKeys() throws Exception {
        String key = "avatars/20261127/sample.png";
        when(storageManager.exists("im-upload", key)).thenReturn(true);
        when(storageManager.getObject("im-upload", key))
                .thenReturn(new ByteArrayInputStream("png-bytes".getBytes(StandardCharsets.UTF_8)));

        FileStorageService.StoredFile stored = service.load(key);
        assertThat(stored.inlinePreview()).isTrue();
        assertThat(stored.contentType()).isEqualTo("image/png");
        assertThat(stored.filename()).isEqualTo("sample.png");
        try (InputStream stream = stored.stream()) {
            assertThat(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("png-bytes");
        }

        assertThatThrownBy(() -> service.load("../secret.png"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FILE_NOT_FOUND);

        when(storageManager.exists("im-upload", "avatars/missing.png")).thenReturn(false);
        assertThatThrownBy(() -> service.load("avatars/missing.png"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FILE_NOT_FOUND);
    }

    @Test
    void uploadBatchSucceedsAndRejectsExceedingMaxBatchCount() {
        List<MultipartFile> validFiles = List.of(
                new MockMultipartFile("files", "a.png", "image/png", "img1".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("files", "b.md", "text/markdown", "# doc".getBytes(StandardCharsets.UTF_8)));

        List<FileUploadVO> results = service.uploadBatch("ATTACHMENT", validFiles);
        assertThat(results).hasSize(2);
        assertThat(results.get(0).getOriginalFilename()).isEqualTo("a.png");
        assertThat(results.get(1).getOriginalFilename()).isEqualTo("b.md");
        verify(storageManager, times(1)).ensureBucket("im-upload");
        verify(storageManager, times(2)).putObject(eq("im-upload"), anyString(),
                any(InputStream.class), anyLong(), anyString());

        List<MultipartFile> tooMany = new ArrayList<>();
        for (int i = 0; i <= FileConstant.MAX_BATCH_UPLOAD_COUNT; i++) {
            tooMany.add(new MockMultipartFile("files", "f" + i + ".png", "image/png", "x".getBytes()));
        }
        assertThatThrownBy(() -> service.uploadBatch("ATTACHMENT", tooMany))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FILE_BATCH_LIMIT_EXCEEDED);
    }

    @Test
    void uploadFallsBackToEndpointWhenPublicBaseUrlMissing() {
        WebAgentProperties properties = new WebAgentProperties();
        properties.getMinio().setBucket("im-upload");
        properties.getMinio().setEndpoint("http://118.24.57.135:9000/");
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("objectStorageManager", storageManager);
        MinioFileStorageServiceImpl fallback = new MinioFileStorageServiceImpl(
                beanFactory.getBeanProvider(ObjectStorageManager.class), properties);

        FileUploadVO vo = fallback.upload("avatars",
                new MockMultipartFile("file", "a.jpg", "image/jpeg", "x".getBytes()));

        assertThat(vo.getUrl()).startsWith("http://118.24.57.135:9000/im-upload/avatars/");
    }

    @Test
    void uploadRejectsPathTraversalDirAndEmptyFile() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "a.png", "image/png", "x".getBytes());

        assertThatThrownBy(() -> service.upload("../etc", file))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.INVALID_PARAM);

        MockMultipartFile empty = new MockMultipartFile("file", "a.png", "image/png", new byte[0]);
        assertThatThrownBy(() -> service.upload("avatars", empty))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.MISSING_PARAM);
    }

    @Test
    void deleteByUrlRemovesMatchingObjectOnly() {
        service.deleteByUrl("http://8.156.40.181/avatars/20261125/abc.png");
        verify(storageManager).deleteObject(eq("im-upload"), eq("avatars/20261125/abc.png"));

        ObjectStorageManager spare = mock(ObjectStorageManager.class);
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("objectStorageManager", spare);
        WebAgentProperties properties = new WebAgentProperties();
        properties.getMinio().setBucket("im-upload");
        properties.getMinio().setPublicBaseUrl("http://8.156.40.181");
        new MinioFileStorageServiceImpl(beanFactory.getBeanProvider(ObjectStorageManager.class), properties)
                .deleteByUrl("https://other-host.com/x.png");
        verify(spare, never()).deleteObject(anyString(), anyString());
    }

    @Test
    void uploadBytesStoresAvatarAndEnforcesTypeAndSizeLimits() {
        byte[] png = "fake-avatar-bytes".getBytes(StandardCharsets.UTF_8);
        FileUploadVO vo = service.uploadBytes(
                new UploadBytesParam("AVATAR", png, "image/png", "png", "oauth-avatar.png"));

        assertThat(vo.getObjectKey()).startsWith("avatars/").endsWith(".png");
        assertThat(vo.getUrl()).isEqualTo("http://8.156.40.181/" + vo.getObjectKey());
        assertThat(vo.getContentType()).isEqualTo("image/png");
        assertThat(vo.getSize()).isEqualTo(png.length);
        assertThat(vo.getOriginalFilename()).isEqualTo("oauth-avatar.png");

        assertThatThrownBy(() -> service.uploadBytes(
                new UploadBytesParam("AVATAR", new byte[0], "image/png", "png", "empty.png")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.MISSING_PARAM);

        assertThatThrownBy(() -> service.uploadBytes(new UploadBytesParam(
                "AVATAR", new byte[(int) (FileConstant.AVATAR_MAX_BYTES + 1)], "image/png", "png", "big.png")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FILE_SIZE_EXCEEDED);

        assertThatThrownBy(() -> service.uploadBytes(
                new UploadBytesParam("AVATAR", png, "text/html", "html", "x.html")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FILE_TYPE_NOT_SUPPORTED);
    }
}
