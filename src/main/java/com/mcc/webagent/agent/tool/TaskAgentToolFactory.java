package com.mcc.webagent.agent.tool;

import com.mcc.webagent.agent.builder.VueTemplateInitializer;
import com.mcc.webagent.agent.sandbox.LazyTaskSandboxSession;
import com.mcc.webagent.agent.task.TaskFilesystemTools;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.service.SiteService;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Task 工作模式工具集工厂（对齐 {@link PptAgentToolFactory}）：
 * 将沙箱文件读写工具、3 个确定性领域工具（{@code init_web_app} / {@code stage_web_preview} / {@code publish_workspace_files}）
 * 与 {@code web_fetch} 的装配逻辑从 {@code TaskModeHandler} 剥离，避免处理器背负过多工具子依赖。
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Component
@RequiredArgsConstructor
public class TaskAgentToolFactory {

    private final SiteService siteService;
    private final PublishService publishService;
    private final VueTemplateInitializer templateInitializer;
    private final ArtifactManager artifactManager;
    private final WebAgentProperties properties;

    public Toolkit createToolkit(LazyTaskSandboxSession sandboxSession) {
        Toolkit toolkit = TaskFilesystemTools.createToolkit(
                sandboxSession.filesystem(), sandboxSession::isVueProjectInitialized);
        toolkit.registerAgentTool(new InitWebAppTool(sandboxSession, siteService, templateInitializer));
        toolkit.registerAgentTool(new StageWebPreviewTool(sandboxSession, siteService, publishService, properties));
        toolkit.registerAgentTool(new PublishWorkspaceFilesTool(sandboxSession, artifactManager, properties));
        toolkit.registerAgentTool(new WebFetchAgentTool());
        return toolkit;
    }
}
