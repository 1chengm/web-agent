package com.mcc.webagent.agent.tool;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * PTC（Programmatic Tool Calling）编排执行工具（{@code run_code}）：
 * <ol>
 *   <li>支持模型编写单段异步 TypeScript/JavaScript 函数体，在沙箱内通过 {@code tools.*} SDK 并发编排多步操作并过滤中间数据；</li>
 *   <li>优先复用容器镜像预装的 {@value #PREINSTALLED_RUNNER_PATH}（配合全局 {@code esbuild}），老镜像下自动懒注入至 {@value #FALLBACK_RUNTIME_DIR}，兼容 Docker 与 AgentRun；</li>
 *   <li>通过随机唯一 Heredoc 边界投递脚本并自动清理临时文件，零转义风险、零宿主机反连依赖。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-26
 */
@Component
public class RunCodeTool implements AgentTool {

    public static final String TOOL_NAME = "run_code";

    static final String PREINSTALLED_RUNNER_PATH = "/usr/local/lib/epsilon-ptc/runner.mjs";
    static final String FALLBACK_RUNTIME_DIR = "/tmp/.epsilon-ptc";
    static final int DEFAULT_TIMEOUT_SECONDS = 180;
    static final int MIN_TIMEOUT_SECONDS = 10;
    static final int MAX_TIMEOUT_SECONDS = 600;
    static final int MAX_CODE_CHARS = 80_000;

    private static final String RUNNER_SCRIPT_B64 = loadClasspathBase64("sandbox/ptc-runner.mjs");
    private static final String HTML2PDF_SCRIPT_B64 = loadClasspathBase64("sandbox/html2pdf.mjs");

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return "【多步编排与批处理首选】在沙箱内执行一段异步 TypeScript/JavaScript 函数体，直接调用内置 `tools.*` SDK"
                + "（tools.sh / readFile / writeFiles / editFile / glob / grep / fetch / html2pdf），"
                + "支持 Promise.all 并发、循环、try/catch 与本地过滤，仅将精简结果 return 或 console.log 返回上下文。"
                + "凡需多步探测、批量抓取、数据解析、生成或综合验收时优先使用本工具一次完成，减少模型往返。";
    }

    @Override
    public Map<String, Object> getParameters() {
        Map<String, Object> props = new LinkedHashMap<>(4);
        props.put("code", Map.of(
                "type", "string",
                "description", "异步 TypeScript/JavaScript 函数体（已处于 async function(tools) 作用域内，可直接 await tools.* 并 return 精简摘要）"));
        props.put("timeoutSeconds", Map.of(
                "type", "integer",
                "description", "执行超时秒数（可选，默认 180，范围 10~600）"));

        Map<String, Object> schema = new LinkedHashMap<>(4);
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("code"));
        return schema;
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> executeCode(param))
                .subscribeOn(Schedulers.boundedElastic());
    }

    ToolResultBlock executeCode(ToolCallParam param) {
        Map<String, Object> input = param != null && param.getInput() != null ? param.getInput() : Map.of();
        Object rawCode = input.get("code");
        String code = rawCode != null ? String.valueOf(rawCode) : "";
        if (code.isBlank()) {
            return ToolResultBlock.error("code 参数不能为空");
        }
        if (code.length() > MAX_CODE_CHARS) {
            return ToolResultBlock.error("code 长度超过单次上限（" + MAX_CODE_CHARS + " 字符），请拆分为阶段脚本执行");
        }

        int timeoutSeconds = parseTimeoutSeconds(input.get("timeoutSeconds"));

        RuntimeContext rc = param != null ? param.getRuntimeContext() : null;
        AbstractFilesystem rawFs = rc != null ? rc.get(AbstractFilesystem.class) : null;
        if (!(rawFs instanceof AbstractSandboxFilesystem fs)) {
            return ToolResultBlock.error("沙箱文件系统未就绪");
        }

        RuntimeBootstrapFlag bootstrapFlag = resolveBootstrapFlag(rc);
        boolean includeFallbackBootstrap = !bootstrapFlag.ready;
        String command = buildSandboxCommand(code, includeFallbackBootstrap);
        ExecuteResponse response = fs.execute(rc, command, timeoutSeconds);
        if (response == null) {
            return ToolResultBlock.error("run_code 执行未返回结果");
        }
        String output = response.output() != null ? response.output().trim() : "";
        if (response.isSuccess() || !output.contains(FALLBACK_RUNTIME_DIR + "/runner.mjs")) {
            bootstrapFlag.ready = true;
        }
        if (response.isSuccess()) {
            return ToolResultBlock.text(output.isEmpty() ? "(ok, no output)" : output);
        }
        int exitCode = response.exitCode() != null ? response.exitCode() : -1;
        String errBody = output.isEmpty() ? "脚本执行失败，无错误输出" : output;
        return ToolResultBlock.error("Exit code: " + exitCode + "\n\n" + errBody);
    }

    static String buildSandboxCommand(String code) {
        return buildSandboxCommand(code, true);
    }

    static String buildSandboxCommand(String code, boolean includeFallbackBootstrap) {
        String nonce = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String delimiter = "__EPSILON_PTC_EOF_" + nonce + "__";
        String scriptPath = FALLBACK_RUNTIME_DIR + "/code_" + nonce + ".ts";

        // 优先使用镜像预装运行时；老镜像首次调用自动懒注入至 /tmp/.epsilon-ptc/（零镜像强依赖），后续调用跳过载荷
        StringBuilder sb = new StringBuilder(code.length() + (includeFallbackBootstrap ? 1024 : 384));
        sb.append("set -e\n");
        sb.append("mkdir -p ").append(FALLBACK_RUNTIME_DIR).append("\n");
        sb.append("if [ -f ").append(PREINSTALLED_RUNNER_PATH).append(" ]; then\n");
        sb.append("  PTC_RUNNER=").append(PREINSTALLED_RUNNER_PATH).append("\n");
        sb.append("else\n");
        sb.append("  PTC_RUNNER=").append(FALLBACK_RUNTIME_DIR).append("/runner.mjs\n");
        if (includeFallbackBootstrap) {
            sb.append("  if [ ! -f \"$PTC_RUNNER\" ] || [ ! -f ").append(FALLBACK_RUNTIME_DIR).append("/html2pdf.mjs ]; then\n");
            sb.append("    printf '%s' '").append(HTML2PDF_SCRIPT_B64)
                    .append("' | base64 -d > ").append(FALLBACK_RUNTIME_DIR).append("/html2pdf.mjs\n");
            sb.append("    printf '%s' '").append(RUNNER_SCRIPT_B64)
                    .append("' | base64 -d > \"$PTC_RUNNER\"\n");
            sb.append("  fi\n");
        }
        sb.append("fi\n");
        sb.append("PTC_SCRIPT='").append(scriptPath).append("'\n");
        sb.append("trap 'rm -f \"$PTC_SCRIPT\"' EXIT\n");
        sb.append("cat <<'").append(delimiter).append("' > \"$PTC_SCRIPT\"\n");
        sb.append(code);
        if (!code.endsWith("\n")) {
            sb.append('\n');
        }
        sb.append(delimiter).append("\n");
        sb.append("node \"$PTC_RUNNER\" \"$PTC_SCRIPT\" \"$PWD\"\n");
        return sb.toString();
    }

    private static RuntimeBootstrapFlag resolveBootstrapFlag(RuntimeContext rc) {
        if (rc == null) {
            return new RuntimeBootstrapFlag();
        }
        RuntimeBootstrapFlag existing = rc.get(RuntimeBootstrapFlag.class);
        if (existing != null) {
            return existing;
        }
        RuntimeBootstrapFlag created = new RuntimeBootstrapFlag();
        rc.put(RuntimeBootstrapFlag.class, created);
        return created;
    }

    private static final class RuntimeBootstrapFlag {
        private volatile boolean ready = false;
    }

    static int parseTimeoutSeconds(Object raw) {
        if (raw == null) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
        int parsed;
        if (raw instanceof Number num) {
            parsed = num.intValue();
        } else {
            try {
                parsed = Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                return DEFAULT_TIMEOUT_SECONDS;
            }
        }
        return Math.max(MIN_TIMEOUT_SECONDS, Math.min(MAX_TIMEOUT_SECONDS, parsed));
    }

    private static String loadClasspathBase64(String resourcePath) {
        ClassPathResource resource = new ClassPathResource(resourcePath);
        try (InputStream in = resource.getInputStream()) {
            byte[] bytes = in.readAllBytes();
            return Base64.getEncoder().encodeToString(bytes);
        } catch (IOException e) {
            throw new IllegalStateException("无法加载内置 PTC 运行时脚本资源: " + resourcePath, e);
        }
    }
}
