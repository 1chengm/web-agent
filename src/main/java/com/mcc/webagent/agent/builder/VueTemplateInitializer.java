package com.mcc.webagent.agent.builder;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Vue 沙箱工作区初始化器，负责下发预置 Vue 3 工程骨架并安装依赖。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
public class VueTemplateInitializer {

    private static final int INIT_TIMEOUT_SECONDS = 240;
    private static final String STARTER_PREFIX = "vue-starter/";
    private static final String PACKAGE_JSON = "package.json";

    static final String INSTALL_DEPS_SCRIPT = """
            set -e
            chown -R "$(id -u):$(id -g)" . || true
            if [ ! -d node_modules ]; then
              command -v pnpm >/dev/null 2>&1 || npm install -g pnpm@9 --registry=https://registry.npmmirror.com
              pnpm install --prefer-offline --registry=https://registry.npmmirror.com
            fi
            """;

    private final List<Map.Entry<String, byte[]>> starterEntries = loadStarterEntries();

    /**
     * 确保沙箱工作区已包含 Vue 工程骨架并完成依赖安装。
     */
    public void ensureInitialized(AbstractSandboxFilesystem fs, RuntimeContext ctx) {
        if (!existsInWorkspace(fs, ctx, PACKAGE_JSON)) {
            uploadChecked(fs, ctx, starterEntries);
        }

        ExecuteResponse resp = fs.execute(ctx, INSTALL_DEPS_SCRIPT, INIT_TIMEOUT_SECONDS);
        if (resp == null || !resp.isSuccess()) {
            String out = resp != null ? resp.output() : "null response";
            Integer code = resp != null ? resp.exitCode() : -1;
            throw new IllegalStateException("Vue 工作区依赖初始化失败 (exit=" + code + "): " + out);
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
