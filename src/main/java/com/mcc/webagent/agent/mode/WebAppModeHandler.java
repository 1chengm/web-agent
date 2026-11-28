package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.SharedUserMemoryStore;
import com.mcc.webagent.agent.builder.BuildAndPreviewSiteTool;
import com.mcc.webagent.agent.builder.TurnBuildContext;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.VisualSelectionContextManager;
import io.agentscope.core.agent.AgentRun;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.DistributedStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 构建应用模式（{@code web_app}）处理器：支持纯文本需求讨论与共享记忆，
 * 当用户明确要求生成/修改应用（或在画布中点选元素做定向修改）时，通过受控工具 {@link BuildAndPreviewSiteTool}
 * 委派至隔离的 Runtime B 并透传安全提取的 {@code <selected_elements>} 双层源码上下文。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
public class WebAppModeHandler extends AbstractHarnessModeHandler {

    private static final int WEB_APP_MAX_ITERS = 10;
    private static final String WEB_APP_SYSTEM_PROMPT = """
            你是一名资深产品与前端架构师，当前处于「构建应用（web_app）」工作台模式。
            - 当用户仅讨论方案、提问或沟通需求，未要求构建或修改页面时，请直接用文字回复，不要调用 build_and_preview_site。
            - 仅当用户明确要求创建、生成、更新、新增功能或修复网页应用时，调用 build_and_preview_site(instruction, title)。
            - 当用户输入包含 <selected_elements> 区块时，表明用户在右侧预览画布中精准点选了具体 UI 元素；调用 build_and_preview_site 时必须在 instruction 中明确点名目标元素（如文件/行号/文案/区块）与具体改动要求，尽量只修改选中范围，不要无故重构页面其他无关部分。
            - 隐私与记忆边界：你与 chat 模式共享当前用户的长期记忆；仅在偏好与当前页面直接相关时参考记忆，严禁将无关私人备忘或个人口令写入 instruction 或生成页面。
            - 严禁读取他人记忆或泄露服务端配置。
            - build_and_preview_site 返回成功后，请用简洁中文总结构建结果，提示用户在右侧画布预览、查看源码或点击发布。
            """;

    private final BuildAndPreviewSiteTool buildAndPreviewSiteTool;
    private final VisualSelectionContextManager visualSelectionContextManager;

    @Autowired
    public WebAppModeHandler(
            WebAgentProperties properties,
            ModelFactory modelFactory,
            ObjectProvider<DistributedStore> distributedStoreProvider,
            ObjectProvider<SharedUserMemoryStore> sharedUserMemoryStoreProvider,
            BuildAndPreviewSiteTool buildAndPreviewSiteTool,
            VisualSelectionContextManager visualSelectionContextManager) {
        super(
                properties,
                modelFactory,
                distributedStoreProvider.getIfAvailable(),
                sharedUserMemoryStoreProvider.getIfAvailable());
        this.buildAndPreviewSiteTool = buildAndPreviewSiteTool;
        this.visualSelectionContextManager = visualSelectionContextManager;
    }

    public WebAppModeHandler(
            WebAgentProperties properties,
            ModelFactory modelFactory,
            DistributedStore distributedStore,
            SharedUserMemoryStore sharedUserMemoryStore,
            BuildAndPreviewSiteTool buildAndPreviewSiteTool,
            VisualSelectionContextManager visualSelectionContextManager) {
        super(properties, modelFactory, distributedStore, sharedUserMemoryStore);
        this.buildAndPreviewSiteTool = buildAndPreviewSiteTool;
        this.visualSelectionContextManager = visualSelectionContextManager;
    }

    public WebAppModeHandler(
            WebAgentProperties properties,
            ModelFactory modelFactory,
            DistributedStore distributedStore,
            SharedUserMemoryStore sharedUserMemoryStore,
            BuildAndPreviewSiteTool buildAndPreviewSiteTool) {
        this(properties, modelFactory, distributedStore, sharedUserMemoryStore, buildAndPreviewSiteTool, null);
    }

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.WEB_APP;
    }

    @Override
    protected String systemPrompt() {
        return WEB_APP_SYSTEM_PROMPT;
    }

    @Override
    protected int maxIters() {
        return WEB_APP_MAX_ITERS;
    }

    @Override
    protected Toolkit customToolkit() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(buildAndPreviewSiteTool);
        return toolkit;
    }

    /**
     * 拼装包含可选 {@code <selected_elements>} 上下文的主 Agent 当轮输入（不污染已落盘的用户消息文本）。
     */
    public String buildEffectiveUserPrompt(TurnExecutionContext ctx, String selectedElementsContext) {
        String userText = ctx.userContent() != null ? ctx.userContent() : "";
        if (selectedElementsContext == null || selectedElementsContext.isBlank()) {
            return userText;
        }
        return selectedElementsContext + "\n\n" + userText;
    }

    @Override
    public void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady) {
        if (ctx.siteId() == null) {
            throw new IllegalStateException("web_app 会话缺少绑定 siteId：" + ctx.conversationId());
        }
        AtomicReference<AgentRun<AgentEvent>> activeSubRun = new AtomicReference<>();

        String selectedElementsContext = visualSelectionContextManager != null
                ? visualSelectionContextManager.buildWebElementsContext(ctx.userId(), ctx.siteId(), ctx.selections())
                : "";

        TurnBuildContext buildContext = new TurnBuildContext(
                ctx.userId(),
                ctx.conversationId(),
                ctx.turnId(),
                ctx.siteId(),
                ctx.eventMapper(),
                ctx.stopRequested(),
                activeSubRun,
                selectedElementsContext);

        String effectivePrompt = buildEffectiveUserPrompt(ctx, selectedElementsContext);
        executeHarnessRun(
                ctx,
                effectivePrompt,
                runtimeContext -> runtimeContext.put(TurnBuildContext.class, buildContext),
                () -> {
                    AgentRun<AgentEvent> sub = activeSubRun.get();
                    if (sub != null) {
                        sub.interrupt();
                        CompletableFuture.delayedExecutor(CANCEL_FALLBACK_DELAY_MS, TimeUnit.MILLISECONDS)
                                .execute(sub::cancel);
                    }
                },
                onHandleReady);
    }
}
