package com.mcc.webagent.strategy.sandbox;

import com.mcc.webagent.agent.sandbox.BoundedAgentRunSandboxClient;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.extensions.sandbox.agentrun.AgentRunFilesystemSpec;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxClientOptions;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import lombok.RequiredArgsConstructor;
import okhttp3.OkHttpClient;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * 阿里云 AgentRun（FC 3.0 MicroVM）云沙箱策略（{@code provider = "agentrun"}）：
 * 复用单例 {@link OkHttpClient} 连接池，委托 SDK 原生 {@link AgentRunSandboxClientOptions#validate()} 完成配置校验，
 * 默认工作区落盘至所有非 root 用户均可写的 {@value #DEFAULT_WORKSPACE_ROOT}（显式配置时原样透传）。
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Component
@RequiredArgsConstructor
public class AgentRunSandboxStrategy implements SandboxProviderStrategy {

    public static final String PROVIDER = "agentrun";
    public static final String DEFAULT_WORKSPACE_ROOT = "/tmp/workspace";
    public static final int DEFAULT_MAX_CONCURRENT = 10;
    public static final int MIN_READ_TIMEOUT_SECONDS = 120;

    private final WebAgentProperties properties;
    private volatile OkHttpClient sharedHttpClient;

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
        WebAgentProperties.Sandbox sandboxCfg = properties.getSandbox();
        WebAgentProperties.Sandbox.AgentRun cfg = sandboxCfg.getAgentrun();
        Assert.notNull(cfg, "已启用 agentrun 沙箱，但缺少 webagent.sandbox.agentrun 配置");

        String workspaceRoot = StringUtils.hasText(sandboxCfg.getWorkspaceRoot())
                ? sandboxCfg.getWorkspaceRoot().trim()
                : DEFAULT_WORKSPACE_ROOT;

        AgentRunFilesystemSpec spec = new AgentRunFilesystemSpec()
                .workspaceRoot(workspaceRoot)
                .readTimeoutSeconds(Math.max(MIN_READ_TIMEOUT_SECONDS, sandboxCfg.getExecTimeoutSeconds()));
        if (StringUtils.hasText(cfg.getApiKey())) {
            spec.apiKey(cfg.getApiKey().trim());
        }
        if (StringUtils.hasText(cfg.getTemplateName())) {
            spec.templateName(cfg.getTemplateName().trim());
        }
        if (StringUtils.hasText(cfg.getMcpServerUrl())) {
            spec.mcpServerUrl(cfg.getMcpServerUrl().trim());
        }
        if (StringUtils.hasText(cfg.getAccountId())) {
            spec.accountId(cfg.getAccountId().trim());
        }
        if (StringUtils.hasText(cfg.getRegion())) {
            spec.region(cfg.getRegion().trim());
        }
        if (StringUtils.hasText(cfg.getDataPlaneBaseUrl())) {
            spec.dataPlaneBaseUrl(cfg.getDataPlaneBaseUrl().trim());
        }

        AgentRunSandboxClientOptions options =
                (AgentRunSandboxClientOptions) spec.toSandboxContext().getClientOptions();
        options.validate();
        options.getResolvedDataPlaneBaseUrl();
        options.setHttpClient(getSharedHttpClient(options));
        spec.client(new BoundedAgentRunSandboxClient(options));
        return spec;
    }

    @Override
    public String environmentGuide() {
        WebAgentProperties.Sandbox cfg = properties.getSandbox();
        String workspaceRoot = StringUtils.hasText(cfg.getWorkspaceRoot())
                ? cfg.getWorkspaceRoot().trim()
                : DEFAULT_WORKSPACE_ROOT;
        return """
                <sandbox_environment>
                运行环境：阿里云 AgentRun 云端 Linux 沙箱（工作区根目录 `%s`，支持联网）。
                已预装核心能力：
                - 运行时：Node 20（npm）、Python 3（pip）、Bash、git、curl、jq。
                - 常用 Python 库：已预装通用数据与办公文档基础库（numpy、pandas、openpyxl、python-docx、Pillow、requests；定制镜像同步预装 matplotlib、seaborn、pypdf、pymupdf/fitz、reportlab、markdown、python-pptx、beautifulsoup4、lxml 与中文字体）。
                - 浏览器与 PDF 导出：沙箱内 Chrome 已常驻运行并开放 CDP 端口 `127.0.0.1:9222`；使用 `agent-browser` 时通过 `agent-browser --cdp 9222 ...` 直接复用常驻浏览器（无需下载浏览器内核）；HTML/网页导出标准 A4 或横竖混排 PDF 直接用内置 `html2pdf <input.html|url> <output.pdf>`（或在 `run_code` 内调用 `tools.html2pdf(...)`，自动复用 9222 CDP）。
                - PTC 运行时：已内置 `run_code`（Node 20 异步 TypeScript/JS 运行时），多步批量操作优先走 `run_code`。
                - 云沙箱运行约束（提前避坑）：
                  1. 上游同步网关对单条 `execute` 有约 30 秒响应超时限制（超时会返回 `HTTP 502`，但容器内进程可能仍在运行）：耗时较长的构建/渲染任务应拆分阶段，或用 `nohup ... > scratch/run.log 2>&1 & echo $! > scratch/run.pid` 后台执行后用独立短命令检查该 PID 与日志（严禁用 `pgrep -f` 误匹配自身命令行导致自等）。
                  2. 容器 `/dev/shm` 仅 64 MB；如需自行启动无头 Chrome（常见路径 `/usr/local/chrome/chrome`），必须同时携带 `--no-sandbox --disable-dev-shm-usage`，否则渲染大文档或加载字体易报 `No space left on device` 崩溃。
                  3. 访问境外站点（如 `github.com`）可能较慢或超时，命令务必加短超时（如 `timeout 20`）；读取网页纯文本优先使用宿主机 `web_fetch`。
                - 若任务需要上述清单之外的依赖，先用 1 次合并命令探测是否已安装再按需处理。
                </sandbox_environment>""".formatted(workspaceRoot);
    }

    private OkHttpClient getSharedHttpClient(AgentRunSandboxClientOptions options) {
        OkHttpClient existing = sharedHttpClient;
        if (existing == null) {
            synchronized (this) {
                existing = sharedHttpClient;
                if (existing == null) {
                    existing = BoundedAgentRunSandboxClient.createSharedHttpClient(
                            options.getConnectTimeoutSeconds(), options.getReadTimeoutSeconds());
                    sharedHttpClient = existing;
                }
            }
        }
        return existing;
    }
}
