package com.mcc.webagent.agent.builder;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileData;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Vue 工作区初始化器：首次构建时从镜像预置目录 {@code /opt/vue-starter} 拷贝骨架；
 * 对已有老站点快照自动补拷 {@code vite-plugin-wa-source-tagger.ts}，
 * 并仅当 {@code vite.config.ts} 严格匹配标准 {@code plugins: [vue()]} 时幂等接入源码定位插件。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
public class VueTemplateInitializer {

    private static final Logger logger = LoggerFactory.getLogger(VueTemplateInitializer.class);
    private static final int INIT_TIMEOUT_SECONDS = 180;
    static final String TAGGER_PRESENT_MARKER = "__WA_SOURCE_TAGGER_PRESENT__";
    static final String TAGGER_PLUGIN_FILE = "vite-plugin-wa-source-tagger.ts";
    static final String VITE_CONFIG_FILE = "vite.config.ts";
    private static final String TAGGER_IMPORT_LINE =
            "import { waSourceTaggerPlugin } from './vite-plugin-wa-source-tagger'";
    private static final Pattern STANDARD_PLUGINS_PATTERN =
            Pattern.compile("plugins\\s*:\\s*\\[\\s*vue\\(\\s*\\)\\s*,?\\s*\\]");
    private static final Pattern VUE_IMPORT_LINE_PATTERN =
            Pattern.compile("(?m)^import\\s+vue\\s+from\\s+['\"]@vitejs/plugin-vue['\"];?\\s*$");

    /**
     * 确保沙箱 {@code /workspace} 具备完整 Vue 工程骨架、源码标注插件与离线依赖。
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

        if (resp.output() != null && resp.output().contains(TAGGER_PRESENT_MARKER)) {
            upgradeLegacyViteConfigIfStandard(fs, ctx);
        }
    }

    /**
     * 构建沙箱工作区初始化与老站点源码标注插件补拷脚本。
     */
    static String buildInitScript() {
        return """
                set -e
                if [ ! -f /workspace/package.json ]; then
                  cp -a /opt/vue-starter/. /workspace/
                elif [ ! -f /workspace/vite-plugin-wa-source-tagger.ts ] && [ -f /opt/vue-starter/vite-plugin-wa-source-tagger.ts ]; then
                  cp -a /opt/vue-starter/vite-plugin-wa-source-tagger.ts /workspace/vite-plugin-wa-source-tagger.ts
                fi
                # 旧镜像中 /opt/vue-starter 由 root 构建，cp -a 会把属主一并带到 /workspace，
                # 导致非 root 的 agent 用户无法改写模板文件（PermissionError），这里强制归一属主。
                chown -R "$(id -u):$(id -g)" /workspace || true
                if [ ! -d /workspace/node_modules ]; then
                  cd /workspace && pnpm install --prefer-offline
                fi
                if [ -f /workspace/vite-plugin-wa-source-tagger.ts ]; then
                  echo "__WA_SOURCE_TAGGER_PRESENT__"
                fi
                """;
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
            logger.info("已为老站点工作区幂等接入 waSourceTaggerPlugin() 至 {}", VITE_CONFIG_FILE);
        } catch (Exception e) {
            logger.warn("老站点 {} 自动补装跳过（不影响正常构建）：{}", VITE_CONFIG_FILE, e.getMessage());
        }
    }
}
