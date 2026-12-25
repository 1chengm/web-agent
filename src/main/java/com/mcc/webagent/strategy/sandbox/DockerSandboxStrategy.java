package com.mcc.webagent.strategy.sandbox;

import com.mcc.webagent.agent.sandbox.StdinDockerSandboxClient;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 本地 Docker 沙箱策略（{@code provider = "docker"}）：
 * 挂载 {@link StdinDockerSandboxClient}、CPU/内存配额、网络模式及严格白名单环境变量过滤。
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Component
@RequiredArgsConstructor
public class DockerSandboxStrategy implements SandboxProviderStrategy {

    public static final String PROVIDER = "docker";
    public static final String DEFAULT_WORKSPACE_ROOT = "/workspace";
    public static final int DEFAULT_MAX_CONCURRENT = 2;

    private static final String ENV_CI_KEY = "CI";
    private static final String ENV_CI_VALUE = "1";

    private static final Set<String> BLOCKED_ENV_KEYS = Set.of(
            "NODE_ENV",
            "DASHSCOPE_API_KEY",
            "OPENAI_API_KEY",
            "OPENAI-API",
            "MINIO_SECRET_KEY",
            "MINIO_ACCESS_KEY",
            "SPRING_DATASOURCE_PASSWORD",
            "SPRING_DATA_REDIS_PASSWORD",
            "JWT_SECRET");

    private final WebAgentProperties properties;

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public int defaultMaxConcurrent() {
        return DEFAULT_MAX_CONCURRENT;
    }

    @Override
    public SandboxFilesystemSpec createSpec() {
        WebAgentProperties.Sandbox cfg = properties.getSandbox();
        String workspaceRoot = StringUtils.hasText(cfg.getWorkspaceRoot())
                ? cfg.getWorkspaceRoot().trim()
                : DEFAULT_WORKSPACE_ROOT;
        DockerFilesystemSpec spec = new DockerFilesystemSpec()
                .client(new StdinDockerSandboxClient())
                .image(cfg.getImage())
                .workspaceRoot(workspaceRoot)
                .cpuCount(cfg.getCpuCount())
                .memorySizeBytes(cfg.getMemorySizeBytes())
                .environment(buildAllowListedEnv());
        if (StringUtils.hasText(cfg.getNetwork())) {
            spec.network(cfg.getNetwork().trim());
        }
        return spec;
    }

    @Override
    public String environmentGuide() {
        WebAgentProperties.Sandbox cfg = properties.getSandbox();
        String workspaceRoot = StringUtils.hasText(cfg.getWorkspaceRoot())
                ? cfg.getWorkspaceRoot().trim()
                : DEFAULT_WORKSPACE_ROOT;
        boolean offline = !StringUtils.hasText(cfg.getNetwork())
                || "none".equalsIgnoreCase(cfg.getNetwork().trim());
        String networkNote = offline
                ? "当前容器网络模式为 none（无外网），查阅公网内容请使用 web_fetch。"
                : "当前容器已启用受控网络（" + cfg.getNetwork().trim() + "），可访问公网资源。";
        return """
                <sandbox_environment>
                运行环境：本地 Docker Linux 沙箱（工作区根目录 `%s`）。
                已预装核心能力：
                - 运行时：Node 20（npm / pnpm 9）、Python 3（`/opt/venv`）、Bash、git、curl。
                - 常用 Python 库：numpy、pandas、matplotlib、seaborn、openpyxl、python-docx、python-pptx、pypdf、pymupdf（fitz）、reportlab、Pillow、markdown、requests、beautifulsoup4、lxml。
                - 浏览器与字体：已预装本地 Chromium、中文字体（Noto CJK）与全局 `agent-browser` CLI，可直接调用 `agent-browser` 进行网页渲染与交互；HTML/网页导出标准 A4 或横竖混排 PDF 直接用内置 `html2pdf <input.html|url> <output.pdf>`（或在 `run_code` 内调用 `tools.html2pdf(...)`）。
                - PTC 运行时：已内置 `run_code`（Node 20 + `esbuild` TypeScript 运行时），多步批量操作优先走 `run_code`。
                - 网络策略：%s
                - 若任务需要上述清单之外的工具或库，先用 1 次合并命令探测后再按需处理。
                </sandbox_environment>""".formatted(workspaceRoot, networkNote);
    }

    /**
     * 按严格白名单过滤容器环境变量，强制注入 {@code CI=1} 并剔除 {@code NODE_ENV} 与密钥类变量。
     */
    public Map<String, String> buildAllowListedEnv() {
        Map<String, String> configured = properties.getSandbox().getEnv();
        Map<String, String> safe = new LinkedHashMap<>(8);
        safe.put(ENV_CI_KEY, ENV_CI_VALUE);
        if (configured == null) {
            return safe;
        }
        for (Map.Entry<String, String> entry : configured.entrySet()) {
            String key = entry.getKey();
            if (!StringUtils.hasText(key) || entry.getValue() == null) {
                continue;
            }
            String upper = key.trim().toUpperCase(Locale.ROOT);
            if (BLOCKED_ENV_KEYS.contains(upper)
                    || upper.contains("SECRET")
                    || upper.contains("PASSWORD")
                    || upper.contains("API_KEY")
                    || upper.contains("TOKEN")) {
                continue;
            }
            safe.put(key.trim(), entry.getValue());
        }
        return safe;
    }
}
