package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.SiteConstant;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.model.dto.SourceZipDTO;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.param.VersionDirParam;
import com.mcc.webagent.model.vo.FileTreeNodeVO;
import com.mcc.webagent.model.vo.SiteFileContentVO;
import com.mcc.webagent.model.vo.SiteVO;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.service.SiteService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SiteCodeServiceImpl} 源码树构建、安全路径防穿越与源码 ZIP 打包上传 MinIO 单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class SiteCodeServiceImplTest {

    private final SiteCodeServiceImpl codeService = new SiteCodeServiceImpl(null, null, null, null);

    @Test
    void buildsCleanTreeExcludingNodeModulesDistGitAndDotEnv(@TempDir Path srcRoot) throws Exception {
        Files.createDirectories(srcRoot.resolve("src/views"));
        Files.createDirectories(srcRoot.resolve("node_modules/vue"));
        Files.createDirectories(srcRoot.resolve("dist/assets"));
        Files.writeString(srcRoot.resolve("package.json"), "{\"name\":\"demo\"}", StandardCharsets.UTF_8);
        Files.writeString(srcRoot.resolve("src/App.vue"), "<template>Hi</template>", StandardCharsets.UTF_8);
        Files.writeString(srcRoot.resolve(".env"), "SECRET=123", StandardCharsets.UTF_8);
        Files.writeString(srcRoot.resolve("node_modules/vue/index.js"), "// dep", StandardCharsets.UTF_8);
        Files.writeString(srcRoot.resolve("dist/index.html"), "<html></html>", StandardCharsets.UTF_8);

        List<FileTreeNodeVO> tree = codeService.buildTree(srcRoot, srcRoot);
        assertThat(tree).extracting(FileTreeNodeVO::getName)
                .containsExactly("src", "package.json");

        SiteFileContentVO appVue = codeService.readFileFromRoot(srcRoot, "src/App.vue");
        assertThat(appVue.getPath()).isEqualTo("src/App.vue");
        assertThat(appVue.getContent()).contains("<template>Hi</template>");
    }

    @Test
    void blocksAllPathTraversalAndSensitiveReads(@TempDir Path srcRoot) throws Exception {
        Files.writeString(srcRoot.resolve("package.json"), "{}", StandardCharsets.UTF_8);

        for (String badPath : List.of(
                "../../etc/passwd",
                "src/../../../etc/passwd",
                "..\\..\\Windows\\win.ini",
                "..%2f..%2fetc%2fpasswd",
                "/etc/passwd",
                "/data/sites/",
                "package.json\0.txt",
                ".env",
                "node_modules/vue/index.js")) {
            assertThatThrownBy(() -> codeService.readFileFromRoot(srcRoot, badPath))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getStatus())
                            .isIn(HttpStatus.BAD_REQUEST, HttpStatus.FORBIDDEN));
        }

        assertThatThrownBy(() -> codeService.readFileFromRoot(srcRoot, "src/DoesNotExist.vue"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    @SuppressWarnings("unchecked")
    void downloadSourceZipPacksCleanFilesAndUploadsToMinio(@TempDir Path srcRoot) throws Exception {
        Files.createDirectories(srcRoot.resolve("src/views"));
        Files.createDirectories(srcRoot.resolve("node_modules/vue"));
        Files.writeString(srcRoot.resolve("package.json"), "{\"name\":\"coffee\"}", StandardCharsets.UTF_8);
        Files.writeString(srcRoot.resolve("src/views/HomeView.vue"), "<template>Coffee</template>", StandardCharsets.UTF_8);
        Files.writeString(srcRoot.resolve(".env"), "API_KEY=leak", StandardCharsets.UTF_8);
        Files.writeString(srcRoot.resolve("node_modules/vue/index.js"), "ignored", StandardCharsets.UTF_8);

        SiteService siteService = Mockito.mock(SiteService.class);
        PublishService publishService = Mockito.mock(PublishService.class);
        ObjectStorageManager storageManager = Mockito.mock(ObjectStorageManager.class);
        ObjectProvider<ObjectStorageManager> provider = Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storageManager);

        WebAgentProperties props = new WebAgentProperties();
        props.getMinio().setBucket("im-upload");

        SiteVO site = new SiteVO();
        site.setId(8L);
        site.setTitle("拾光手冲 · 精品咖啡馆官网");

        when(siteService.getSite(2L, 8L)).thenReturn(site);
        when(publishService.ensureLocalVersionDir(any(VersionDirParam.class))).thenReturn(srcRoot);
        when(storageManager.exists("im-upload", "site-zips/2/8/v1-src.zip")).thenReturn(false);

        SiteCodeServiceImpl svc = new SiteCodeServiceImpl(siteService, publishService, provider, props);
        SourceZipDTO archive = svc.downloadSourceZip(new SiteVersionParam(2L, 8L, 1));

        assertThat(archive.getFilename()).endsWith("-v1.zip");
        assertThat(archive.getBytes()).isNotEmpty();

        List<String> entries = new ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(archive.getBytes()), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.add(entry.getName());
            }
        }
        assertThat(entries).containsExactlyInAnyOrder(
                "site-8-v1/package.json",
                "site-8-v1/src/views/HomeView.vue");

        verify(storageManager).ensureBucket("im-upload");
        verify(storageManager).putBytes(
                eq("im-upload"),
                eq("site-zips/2/8/v1-src.zip"),
                any(byte[].class),
                eq(SiteConstant.ZIP_CONTENT_TYPE));
    }

    @Test
    @SuppressWarnings("unchecked")
    void downloadSourceZipReusesCachedObjectFromMinio() {
        SiteService siteService = Mockito.mock(SiteService.class);
        PublishService publishService = Mockito.mock(PublishService.class);
        ObjectStorageManager storageManager = Mockito.mock(ObjectStorageManager.class);
        ObjectProvider<ObjectStorageManager> provider = Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storageManager);

        WebAgentProperties props = new WebAgentProperties();
        props.getMinio().setBucket("im-upload");

        SiteVO site = new SiteVO();
        site.setId(8L);
        site.setTitle("拾光手冲");
        byte[] cachedBytes = new byte[]{0x50, 0x4B, 0x05, 0x06};

        when(siteService.getSite(2L, 8L)).thenReturn(site);
        when(storageManager.exists("im-upload", "site-zips/2/8/v1-src.zip")).thenReturn(true);
        when(storageManager.getObject("im-upload", "site-zips/2/8/v1-src.zip"))
                .thenReturn(new ByteArrayInputStream(cachedBytes));

        SiteCodeServiceImpl svc = new SiteCodeServiceImpl(siteService, publishService, provider, props);
        SourceZipDTO archive = svc.downloadSourceZip(new SiteVersionParam(2L, 8L, 1));

        assertThat(archive.getFilename()).isEqualTo("拾光手冲-v1.zip");
        assertThat(archive.getBytes()).isEqualTo(cachedBytes);
        verify(publishService, never()).ensureLocalVersionDir(any(VersionDirParam.class));
    }
}
