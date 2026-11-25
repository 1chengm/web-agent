package com.mcc.webagent.site;

import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.site.impl.SiteCodeServiceImpl;
import com.mcc.webagent.site.vo.FileTreeNodeVO;
import com.mcc.webagent.site.vo.SiteFileContentVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link SiteCodeServiceImpl} 源码树构建与安全路径防穿越单元测试。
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
}
