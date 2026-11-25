package com.mcc.webagent.agent.builder;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import org.springframework.stereotype.Component;

/**
 * Vue 工作区初始化器：首次构建时从镜像预置目录 {@code /opt/vue-starter} 拷贝骨架，
 * 并在缺少 {@code node_modules} 时执行 {@code pnpm install --prefer-offline} 复用离线硬链接依赖。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
public class VueTemplateInitializer {

    private static final int INIT_TIMEOUT_SECONDS = 180;

    /**
     * 确保沙箱 {@code /workspace} 具备完整 Vue 工程骨架及依赖。
     *
     * @param fs  沙箱文件系统
     * @param ctx 运行时上下文
     */
    public void ensureInitialized(AbstractSandboxFilesystem fs, RuntimeContext ctx) {
        String initScript = """
                set -e
                if [ ! -f /workspace/package.json ]; then
                  cp -a /opt/vue-starter/. /workspace/
                fi
                # 旧镜像中 /opt/vue-starter 由 root 构建，cp -a 会把属主一并带到 /workspace，
                # 导致非 root 的 agent 用户无法改写模板文件（PermissionError），这里强制归一属主。
                chown -R "$(id -u):$(id -g)" /workspace || true
                if [ ! -d /workspace/node_modules ]; then
                  cd /workspace && pnpm install --prefer-offline
                fi
                """;
        ExecuteResponse resp = fs.execute(ctx, initScript, INIT_TIMEOUT_SECONDS);
        if (resp == null || !resp.isSuccess()) {
            String out = resp != null ? resp.output() : "null response";
            Integer code = resp != null ? resp.exitCode() : -1;
            throw new IllegalStateException("Vue 工作区初始化失败 (exit=" + code + "): " + out);
        }
    }
}
