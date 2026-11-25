package com.mcc.webagent.site;

import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.constant.SiteConsts;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.site.entity.DeployVersionDO;
import com.mcc.webagent.site.entity.SiteDO;
import com.mcc.webagent.site.impl.SiteCodeServiceImpl;
import com.mcc.webagent.site.vo.FileTreeNodeVO;
import com.mcc.webagent.site.vo.SiteFileContentVO;
import com.mcc.webagent.site.vo.SourceZipVO;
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

    private final SiteCodeServiceImpl codeService = new SiteCodeServiceImpl(null);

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
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> assertThat(((ApiException) ex).getStatus())
                            .isIn(HttpStatus.BAD_REQUEST, HttpStatus.FORBIDDEN));
        }

        assertThatThrownBy(() -> codeService.readFileFromRoot(srcRoot, "src/DoesNotExist.vue"))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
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

        PublishService publishService = Mockito.mock(PublishService.class);
        ObjectStoragePort storagePort = Mockito.mock(ObjectStoragePort.class);
        ObjectProvider<ObjectStoragePort> provider = Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storagePort);

        WebAgentProperties props = new WebAgentProperties();
        props.getMinio().setBucket("im-upload");

        SiteDO site = new SiteDO();
        site.setId(8L);
        site.setUserId(2L);
        site.setTitle("拾光手冲 · 精品咖啡馆官网");
        DeployVersionDO dv = new DeployVersionDO();
        dv.setVersion(1);

        when(publishService.requireSiteOwned(2L, 8L)).thenReturn(site);
        when(publishService.findDeployVersion(8L, 1)).thenReturn(dv);
        when(publishService.ensureLocalVersionDir(2L, 8L, dv, true)).thenReturn(srcRoot);
        when(storagePort.exists("im-upload", "site-zips/2/8/v1-src.zip")).thenReturn(false);

        SiteCodeServiceImpl svc = new SiteCodeServiceImpl(publishService, provider, props);
        SourceZipVO archive = svc.downloadSourceZip(2L, 8L, 1);

        assertThat(archive.filename()).endsWith("-v1.zip");
        assertThat(archive.bytes()).isNotEmpty();

        List<String> entries = new ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(archive.bytes()), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.add(entry.getName());
            }
        }
        assertThat(entries).containsExactlyInAnyOrder(
                "site-8-v1/package.json",
                "site-8-v1/src/views/HomeView.vue");

        verify(storagePort).ensureBucket("im-upload");
        verify(storagePort).putBytes(
                eq("im-upload"),
                eq("site-zips/2/8/v1-src.zip"),
                any(byte[].class),
                eq(SiteConsts.ZIP_CONTENT_TYPE));
    }

    @Test
    @SuppressWarnings("unchecked")
    void downloadSourceZipReusesCachedObjectFromMinio() {
        PublishService publishService = Mockito.mock(PublishService.class);
        ObjectStoragePort storagePort = Mockito.mock(ObjectStoragePort.class);
        ObjectProvider<ObjectStoragePort> provider = Mockito.mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storagePort);

        WebAgentProperties props = new WebAgentProperties();
        props.getMinio().setBucket("im-upload");

        SiteDO site = new SiteDO();
        site.setId(8L);
        site.setUserId(2L);
        site.setTitle("拾光手冲");
        DeployVersionDO dv = new DeployVersionDO();
        dv.setVersion(1);
        byte[] cachedBytes = new byte[]{0x50, 0x4B, 0x05, 0x06};

        when(publishService.requireSiteOwned(2L, 8L)).thenReturn(site);
        when(publishService.findDeployVersion(8L, 1)).thenReturn(dv);
        when(storagePort.exists("im-upload", "site-zips/2/8/v1-src.zip")).thenReturn(true);
        when(storagePort.getObject("im-upload", "site-zips/2/8/v1-src.zip"))
                .thenReturn(new ByteArrayInputStream(cachedBytes));

        SiteCodeServiceImpl svc = new SiteCodeServiceImpl(publishService, provider, props);
        SourceZipVO archive = svc.downloadSourceZip(2L, 8L, 1);

        assertThat(archive.filename()).isEqualTo("拾光手冲-v1.zip");
        assertThat(archive.bytes()).isEqualTo(cachedBytes);
        verify(publishService, never()).ensureLocalVersionDir(any(), any(), any(), eq(true));
    }
}
