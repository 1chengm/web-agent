package com.mcc.webagent.file;

import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.file.impl.MinioFileStorageServiceImpl;
import com.mcc.webagent.site.ObjectStoragePort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockMultipartFile;

import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * {@link MinioFileStorageServiceImpl} 上传路径、URL 拼装与非图片拦截单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class FileStorageServiceTest {

    private ObjectStoragePort storagePort;
    private MinioFileStorageServiceImpl service;

    @BeforeEach
    void setUp() {
        storagePort = mock(ObjectStoragePort.class);
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("objectStoragePort", storagePort);

        WebAgentProperties properties = new WebAgentProperties();
        properties.getMinio().setBucket("im-upload");
        properties.getMinio().setEndpoint("http://118.24.57.135:9000");
        properties.getMinio().setPublicBaseUrl("http://8.156.40.181");

        service = new MinioFileStorageServiceImpl(
                beanFactory.getBeanProvider(ObjectStoragePort.class), properties);
    }

    @Test
    void uploadPutsObjectAndReturnsFullPublicUrl() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "avatar.png", "image/png", "fake-png".getBytes());

        var vo = service.upload("avatars", file);

        assertThat(vo.getObjectKey()).startsWith("avatars/").endsWith(".png");
        assertThat(vo.getUrl()).startsWith("http://8.156.40.181/" + vo.getObjectKey());
        assertThat(vo.getContentType()).isEqualTo("image/png");
        assertThat(vo.getSize()).isEqualTo(file.getSize());
        verify(storagePort).ensureBucket("im-upload");
        verify(storagePort).putObject(eq("im-upload"), eq(vo.getObjectKey()),
                any(InputStream.class), anyLong(), eq("image/png"));
    }

    @Test
    void uploadFallsBackToEndpointWhenPublicBaseUrlMissing() {
        WebAgentProperties properties = new WebAgentProperties();
        properties.getMinio().setBucket("im-upload");
        properties.getMinio().setEndpoint("http://118.24.57.135:9000/");
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("objectStoragePort", storagePort);
        MinioFileStorageServiceImpl fallback = new MinioFileStorageServiceImpl(
                beanFactory.getBeanProvider(ObjectStoragePort.class), properties);

        var vo = fallback.upload("avatars",
                new MockMultipartFile("file", "a.jpg", "image/jpeg", "x".getBytes()));

        assertThat(vo.getUrl()).startsWith("http://118.24.57.135:9000/im-upload/avatars/");
    }

    @Test
    void uploadRejectsNonImageFile() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "note.txt", "text/plain", "hello".getBytes());

        assertThatThrownBy(() -> service.upload("avatars", file))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("仅支持");
    }

    @Test
    void uploadRejectsPathTraversalDir() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "a.png", "image/png", "x".getBytes());

        assertThatThrownBy(() -> service.upload("../etc", file))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void uploadRejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[0]);

        assertThatThrownBy(() -> service.upload("avatars", file))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void deleteByUrlRemovesMatchingObjectOnly() {
        service.deleteByUrl("http://8.156.40.181/avatars/20261125/abc.png");
        verify(storagePort).deleteObject(eq("im-upload"), eq("avatars/20261125/abc.png"));

        ObjectStoragePort spare = mock(ObjectStoragePort.class);
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("objectStoragePort", spare);
        WebAgentProperties properties = new WebAgentProperties();
        properties.getMinio().setBucket("im-upload");
        properties.getMinio().setPublicBaseUrl("http://8.156.40.181");
        new MinioFileStorageServiceImpl(beanFactory.getBeanProvider(ObjectStoragePort.class), properties)
                .deleteByUrl("https://other-host.com/x.png");
        verify(spare, org.mockito.Mockito.never()).deleteObject(anyString(), anyString());
    }
}