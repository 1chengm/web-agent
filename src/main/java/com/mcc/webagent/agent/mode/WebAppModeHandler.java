package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.SharedUserMemoryStore;
import com.mcc.webagent.agent.builder.BuildAndPreviewSiteTool;
import com.mcc.webagent.agent.builder.TurnBuildContext;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.core.agent.AgentRun;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 构建应用模式（{@code web_app}）处理器：支持纯文本需求讨论与共享记忆，
 * 当用户明确要求生成/修改应用时，通过受控工具 {@link BuildAndPreviewSiteTool} 委派至隔离的 Runtime B。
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
            - 隐私与记忆边界：你与 chat 模式共享当前用户的长期记忆；仅在偏好与当前页面直接相关时参考记忆，严禁将无关私人备忘或个人口令写入 instruction 或生成页面。
            - 严禁读取他人记忆或泄露服务端配置。
            - build_and_preview_site 返回成功后，请用简洁中文总结构建结果，提示用户在右侧画布预览、查看源码或点击发布。
            """;

    private final BuildAndPreviewSiteTool buildAndPreviewSiteTool;

    @Autowired
    public WebAppModeHandler(
            WebAgentProperties properties,
            ModelFactory modelFactory,
            ObjectProvider<DistributedStore> distributedStoreProvider,
            ObjectProvider<SharedUserMemoryStore> sharedUserMemoryStoreProvider,
            BuildAndPreviewSiteTool buildAndPreviewSiteTool) {
        super(
                properties,
                modelFactory,
                distributedStoreProvider.getIfAvailable(),
                sharedUserMemoryStoreProvider.getIfAvailable());
        this.buildAndPreviewSiteTool = buildAndPreviewSiteTool;
    }

    public WebAppModeHandler(
            WebAgentProperties properties,
            ModelFactory modelFactory,
            DistributedStore distributedStore,
            SharedUserMemoryStore sharedUserMemoryStore,
            BuildAndPreviewSiteTool buildAndPreviewSiteTool) {
        super(properties, modelFactory, distributedStore, sharedUserMemoryStore);
        this.buildAndPreviewSiteTool = buildAndPreviewSiteTool;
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

    @Override
    public void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady) {
        if (ctx.siteId() == null) {
            throw new IllegalStateException("web_app 会话缺少绑定 siteId：" + ctx.conversationId());
        }
        HarnessAgent agent = getOrCreateAgent();
        AtomicReference<AgentRun<AgentEvent>> activeSubRun = new AtomicReference<>();

        TurnBuildContext buildContext = new TurnBuildContext(
                ctx.userId(),
                ctx.conversationId(),
                ctx.turnId(),
                ctx.siteId(),
                ctx.eventMapper(),
                ctx.stopRequested(),
                activeSubRun);

        RuntimeContext runtimeContext = RuntimeContext.builder()
                .userId(String.valueOf(ctx.userId()))
                .sessionId(ctx.sessionId())
                .build();
        runtimeContext.put(AgentEventMapper.class, ctx.eventMapper());
        runtimeContext.put(TurnBuildContext.class, buildContext);

        Msg inputMsg = Msg.builder()
                .role(MsgRole.USER)
                .textContent(ctx.buildPromptWithOptionalSeed())
                .build();

        AgentRun<AgentEvent> run = agent.prepareRun(List.of(inputMsg), runtimeContext);
        if (onHandleReady != null) {
            onHandleReady.accept(() -> {
                ctx.stopRequested().set(true);
                AgentRun<AgentEvent> sub = activeSubRun.get();
                if (sub != null) {
                    sub.interrupt();
                    CompletableFuture.delayedExecutor(CANCEL_FALLBACK_DELAY_MS, TimeUnit.MILLISECONDS)
                            .execute(sub::cancel);
                }
                run.interrupt();
                agent.interrupt(runtimeContext);
                CompletableFuture.delayedExecutor(CANCEL_FALLBACK_DELAY_MS, TimeUnit.MILLISECONDS)
                        .execute(run::cancel);
            });
        }

        run.stream()
                .doOnNext(event -> {
                    if (ctx.stopRequested().get()) {
                        run.interrupt();
                        return;
                    }
                    ctx.eventMapper().handleAgentEvent(event, EventSourceEnum.MAIN, ModelSlotEnum.CHAT);
                })
                .blockLast();
    }
}
