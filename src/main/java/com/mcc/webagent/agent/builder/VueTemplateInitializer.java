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
 * Vue 工作区初始化器：
 * <ul>
 *   <li>本地 Docker 预热镜像存在 {@code /opt/vue-starter} 时，走原有零拷贝离线初始化路径；</li>
 *   <li>阿里云 AgentRun 官方 AIO 等无预置骨架的云沙箱，自动下发 classpath 内嵌的 {@code vue-starter} 模板并按需安装 {@code pnpm} 与依赖；</li>
 *   <li>对已有老站点快照自动补拷 {@code vite-plugin-wa-source-tagger.ts}，并幂等接入源码定位插件。</li>
 * </ul>
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@Slf4j
public class VueTemplateInitializer {

    private static final int INIT_TIMEOUT_SECONDS = 240;
    private static final String EMBEDDED_STARTER_MARKER = "vue-starter/";
    private static final String EMBEDDED_STARTER_PATTERN = "classpath*:vue-starter/**/*";

    static final String TAGGER_PRESENT_MARKER = "__WA_SOURCE_TAGGER_PRESENT__";
    static final String NEED_EMBEDDED_STARTER_MARKER = "__WA_NEED_EMBEDDED_STARTER__";
    static final String TAGGER_PLUGIN_FILE = "vite-plugin-wa-source-tagger.ts";
    static final String VITE_CONFIG_FILE = "vite.config.ts";
    private static final String TAGGER_IMPORT_LINE =
            "import { waSourceTaggerPlugin } from './vite-plugin-wa-source-tagger'";
    private static final Pattern STANDARD_PLUGINS_PATTERN =
            Pattern.compile("plugins\\s*:\\s*\\[\\s*vue\\(\\s*\\)\\s*,?\\s*\\]");
    private static final Pattern VUE_IMPORT_LINE_PATTERN =
            Pattern.compile("(?m)^import\\s+vue\\s+from\\s+['\"]@vitejs/plugin-vue['\"];?\\s*$");

    /**
     * 确保沙箱 {@code /workspace} 具备完整 Vue 工程骨架、源码标注插件与依赖。
     *
     * @param fs  沙箱文件系统
     * @param ctx 运行时上下文
     */
    public void ensureInitialized(AbstractSandboxFilesystem fs, RuntimeContext ctx) {
        ExecuteResponse resp = fs.execute(ctx, buildInitScript(), INIT_TIMEOUT_SECONDS);
        if (resp == null || !resp.isSuccess()) {
            String out = resp != null ? resp.output() : "null response";
            Integer code = resp != null ? resp.exitCode() : -1;
            throw new IllegalStateException("Vue 工作区初始化失败 (exit=" + code + "): " + out);
        }

        String output = resp.output() != null ? resp.output() : "";
        if (output.contains(NEED_EMBEDDED_STARTER_MARKER)) {
            uploadEmbeddedStarter(fs, ctx);
            ExecuteResponse installResp = fs.execute(ctx, buildInstallDepsScript(), INIT_TIMEOUT_SECONDS);
            if (installResp == null || !installResp.isSuccess()) {
                String out = installResp != null ? installResp.output() : "null response";
                Integer code = installResp != null ? installResp.exitCode() : -1;
                throw new IllegalStateException("Vue 工作区依赖安装失败 (exit=" + code + "): " + out);
            }
            return;
        }

        if (output.contains(TAGGER_PRESENT_MARKER)) {
            upgradeLegacyViteConfigIfStandard(fs, ctx);
        }
    }

    /**
     * 构建沙箱工作区初始化脚本：Docker 镜像优先复用 {@code /opt/vue-starter}，官方 AIO 等无预置镜像返回内嵌下发标记。
     */
    static String buildInitScript() {
        return """
                set -e
                if [ ! -f /workspace/package.json ]; then
                  if [ -f /opt/vue-starter/package.json ]; then
                    cp -a /opt/vue-starter/. /workspace/
                  else
                    echo "__WA_NEED_EMBEDDED_STARTER__"
                    exit 0
                  fi
                elif [ ! -f /workspace/vite-plugin-wa-source-tagger.ts ] && [ -f /opt/vue-starter/vite-plugin-wa-source-tagger.ts ]; then
                  cp -a /opt/vue-starter/vite-plugin-wa-source-tagger.ts /workspace/vite-plugin-wa-source-tagger.ts
                fi
                # 旧镜像中 /opt/vue-starter 由 root 构建，cp -a 会把属主一并带到 /workspace，
                # 导致非 root 的 agent 用户无法改写模板文件（PermissionError），这里强制归一属主。
                chown -R "$(id -u):$(id -g)" /workspace || true
                if [ ! -d /workspace/node_modules ]; then
                  command -v pnpm >/dev/null 2>&1 || npm install -g pnpm@9 --registry=https://registry.npmmirror.com
                  cd /workspace && pnpm install --prefer-offline --registry=https://registry.npmmirror.com
                fi
                if [ -f /workspace/vite-plugin-wa-source-tagger.ts ]; then
                  echo "__WA_SOURCE_TAGGER_PRESENT__"
                fi
                """;
    }

    static String buildInstallDepsScript() {
        return """
                set -e
                command -v pnpm >/dev/null 2>&1 || npm install -g pnpm@9 --registry=https://registry.npmmirror.com
                cd /workspace && pnpm install --prefer-offline --registry=https://registry.npmmirror.com
                """;
    }

    private void uploadEmbeddedStarter(AbstractSandboxFilesystem fs, RuntimeContext ctx) {
        List<Map.Entry<String, byte[]>> entries = loadEmbeddedStarterEntries();
        if (entries.isEmpty()) {
            throw new IllegalStateException("容器缺少 /opt/vue-starter 且服务端未打包内嵌 vue-starter 模板");
        }
        List<FileUploadResponse> responses = fs.uploadFiles(ctx, entries);
        if (responses != null) {
            for (FileUploadResponse r : responses) {
                if (r != null && !r.isSuccess()) {
                    throw new IllegalStateException("下发内嵌 Vue 模板文件失败: " + r.path() + " -> " + r.error());
                }
            }
        }
        log.info("已向官方云沙箱下发内嵌 Vue 3 工程骨架（{} 个文件）", entries.size());
    }

    static List<Map.Entry<String, byte[]>> loadEmbeddedStarterEntries() {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        try {
            Resource[] resources = resolver.getResources(EMBEDDED_STARTER_PATTERN);
            List<Map.Entry<String, byte[]>> entries = new ArrayList<>(resources.length);
            for (Resource resource : resources) {
                if (!resource.isReadable()) {
                    continue;
                }
                String url = resource.getURL().toString().replace('\\', '/');
                int idx = url.indexOf(EMBEDDED_STARTER_MARKER);
                if (idx < 0) {
                    continue;
                }
                String relativePath = url.substring(idx + EMBEDDED_STARTER_MARKER.length());
                if (relativePath.isBlank() || relativePath.endsWith("/")) {
                    continue;
                }
                entries.add(Map.entry(relativePath, resource.getContentAsByteArray()));
            }
            return entries;
        } catch (IOException e) {
            throw new IllegalStateException("读取内嵌 vue-starter 模板资源失败", e);
        }
    }

    /**
     * 仅当 {@code vite.config.ts} 严格匹配标准 {@code plugins: [vue()]}（忽略空白与尾逗号）
     * 且尚未注册 {@code waSourceTaggerPlugin} 时返回幂等补丁后的内容；自定义配置返回 {@link Optional#empty()} 保持原样。
     */
    static Optional<String> patchStandardViteConfig(String originalContent) {
        if (originalContent == null || originalContent.isBlank()) {
            return Optional.empty();
        }
        if (originalContent.contains("waSourceTaggerPlugin")) {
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

    private void upgradeLegacyViteConfigIfStandard(AbstractSandboxFilesystem fs, RuntimeContext ctx) {
        try {
            ReadResult readResult = fs.read(ctx, VITE_CONFIG_FILE, 0, 0);
            if (readResult == null || !readResult.isSuccess()) {
                return;
            }
            FileData data = readResult.fileData();
            String content = data != null ? data.content() : null;
            Optional<String> patched = patchStandardViteConfig(content);
            if (patched.isEmpty()) {
                return;
            }
            fs.uploadFiles(ctx, List.of(Map.entry(
                    VITE_CONFIG_FILE, patched.get().getBytes(StandardCharsets.UTF_8))));
            log.info("已为老站点工作区幂等接入 waSourceTaggerPlugin() 至 {}", VITE_CONFIG_FILE);
        } catch (Exception e) {
            log.warn("老站点 {} 自动补装跳过（不影响正常构建）：{}", VITE_CONFIG_FILE, e.getMessage());
        }
    }
}
