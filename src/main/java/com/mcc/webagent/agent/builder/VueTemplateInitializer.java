package com.mcc.webagent.agent.builder;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileData;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Vue 工作区初始化器（Docker 与阿里云 AgentRun 官方 AIO 统一单一路线）：
 * <ul>
 *   <li>新工作区直接从 {@code classpath:vue-starter/} 下发预置 Vue 3 骨架（58KB，单一数据源）；</li>
 *   <li>老工作区缺失源码标注插件时自动补传 {@code vite-plugin-wa-source-tagger.ts} 并幂等补丁标准 {@code vite.config.ts}；</li>
 *   <li>统一执行单条依赖就绪命令（按需安装 {@code pnpm@9} 并优先命中本地离线仓库 {@code pnpm install --prefer-offline}）。</li>
 * </ul>
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@Slf4j
public class VueTemplateInitializer {

    private static final int INIT_TIMEOUT_SECONDS = 240;
    private static final String STARTER_PREFIX = "vue-starter/";
    private static final String PACKAGE_JSON = "package.json";
    static final String TAGGER_PLUGIN_FILE = "vite-plugin-wa-source-tagger.ts";
    static final String VITE_CONFIG_FILE = "vite.config.ts";
    private static final String TAGGER_IMPORT_LINE =
            "import { waSourceTaggerPlugin } from './vite-plugin-wa-source-tagger'";
    private static final Pattern STANDARD_PLUGINS_PATTERN =
            Pattern.compile("plugins\\s*:\\s*\\[\\s*vue\\(\\s*\\)\\s*,?\\s*\\]");
    private static final Pattern VUE_IMPORT_LINE_PATTERN =
            Pattern.compile("(?m)^import\\s+vue\\s+from\\s+['\"]@vitejs/plugin-vue['\"];?\\s*$");

    static final String INSTALL_DEPS_SCRIPT = """
            set -e
            chown -R "$(id -u):$(id -g)" /workspace || true
            if [ ! -d /workspace/node_modules ]; then
              command -v pnpm >/dev/null 2>&1 || npm install -g pnpm@9 --registry=https://registry.npmmirror.com
              cd /workspace && pnpm install --prefer-offline --registry=https://registry.npmmirror.com
            fi
            """;

    private final List<Map.Entry<String, byte[]>> starterEntries = loadStarterEntries();

    /**
     * 确保沙箱 {@code /workspace} 具备完整 Vue 工程骨架、源码标注插件与依赖。
     */
    public void ensureInitialized(AbstractSandboxFilesystem fs, RuntimeContext ctx) {
        if (!existsInWorkspace(fs, ctx, PACKAGE_JSON)) {
            uploadChecked(fs, ctx, starterEntries);
        } else {
            backfillLegacySourceTagger(fs, ctx);
        }

        ExecuteResponse resp = fs.execute(ctx, INSTALL_DEPS_SCRIPT, INIT_TIMEOUT_SECONDS);
        if (resp == null || !resp.isSuccess()) {
            String out = resp != null ? resp.output() : "null response";
            Integer code = resp != null ? resp.exitCode() : -1;
            throw new IllegalStateException("Vue 工作区依赖初始化失败 (exit=" + code + "): " + out);
        }
    }

    /**
     * 仅当 {@code vite.config.ts} 严格匹配标准 {@code plugins: [vue()]}（忽略空白与尾逗号）
     * 且尚未注册 {@code waSourceTaggerPlugin} 时返回幂等补丁后的内容；自定义配置返回 {@link Optional#empty()} 保持原样。
     */
    static Optional<String> patchStandardViteConfig(String originalContent) {
        if (originalContent == null || originalContent.isBlank()
                || originalContent.contains("waSourceTaggerPlugin")) {
            return Optional.empty();
        }
        Matcher pluginsMatcher = STANDARD_PLUGINS_PATTERN.matcher(originalContent);
        if (!pluginsMatcher.find()) {
            return Optional.empty();
        }
        String updated = pluginsMatcher.replaceFirst("plugins: [waSourceTaggerPlugin(), vue()]");
        Matcher vueImportMatcher = VUE_IMPORT_LINE_PATTERN.matcher(updated);
        if (vueImportMatcher.find()) {
            String matchedLine = vueImportMatcher.group();
            updated = vueImportMatcher.replaceFirst(Matcher.quoteReplacement(matchedLine + "\n" + TAGGER_IMPORT_LINE));
        } else {
            updated = TAGGER_IMPORT_LINE + "\n" + updated;
        }
        return Optional.of(updated);
    }

    private void backfillLegacySourceTagger(AbstractSandboxFilesystem fs, RuntimeContext ctx) {
        if (!existsInWorkspace(fs, ctx, TAGGER_PLUGIN_FILE)) {
            starterEntries.stream()
                    .filter(e -> TAGGER_PLUGIN_FILE.equals(e.getKey()))
                    .findFirst()
                    .ifPresent(entry -> uploadChecked(fs, ctx, List.of(entry)));
        }
        try {
            ReadResult readResult = fs.read(ctx, VITE_CONFIG_FILE, 0, 0);
            FileData data = readResult != null && readResult.isSuccess() ? readResult.fileData() : null;
            Optional<String> patched = patchStandardViteConfig(data != null ? data.content() : null);
            if (patched.isPresent()) {
                uploadChecked(fs, ctx, List.of(Map.entry(
                        VITE_CONFIG_FILE, patched.get().getBytes(StandardCharsets.UTF_8))));
                log.info("已为老站点工作区幂等接入 waSourceTaggerPlugin() 至 {}", VITE_CONFIG_FILE);
            }
        } catch (Exception e) {
            log.warn("老站点 {} 自动补装跳过（不影响正常构建）：{}", VITE_CONFIG_FILE, e.getMessage());
        }
    }

    private static boolean existsInWorkspace(AbstractSandboxFilesystem fs, RuntimeContext ctx, String path) {
        ReadResult res = fs.read(ctx, path, 0, 1);
        return res != null && res.isSuccess();
    }

    private static void uploadChecked(
            AbstractSandboxFilesystem fs, RuntimeContext ctx, List<Map.Entry<String, byte[]>> entries) {
        List<FileUploadResponse> responses = fs.uploadFiles(ctx, entries);
        if (responses != null) {
            for (FileUploadResponse r : responses) {
                if (r != null && !r.isSuccess()) {
                    throw new IllegalStateException("写入 Vue 骨架文件失败: " + r.path() + " -> " + r.error());
                }
            }
        }
    }

    private static List<Map.Entry<String, byte[]>> loadStarterEntries() {
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:" + STARTER_PREFIX + "**/*");
            List<Map.Entry<String, byte[]>> entries = new ArrayList<>(resources.length);
            for (Resource resource : resources) {
                if (!resource.isReadable()) {
                    continue;
                }
                String url = resource.getURL().toString().replace('\\', '/');
                int idx = url.indexOf(STARTER_PREFIX);
                if (idx < 0) {
                    continue;
                }
                String relPath = url.substring(idx + STARTER_PREFIX.length());
                if (!relPath.isBlank() && !relPath.endsWith("/")) {
                    entries.add(Map.entry(relPath, resource.getContentAsByteArray()));
                }
            }
            if (entries.isEmpty()) {
                throw new IllegalStateException("未在 classpath:vue-starter/ 下找到 Vue 骨架模板资源");
            }
            return List.copyOf(entries);
        } catch (IOException e) {
            throw new IllegalStateException("加载 classpath:vue-starter/ 模板资源失败", e);
        }
    }
}
