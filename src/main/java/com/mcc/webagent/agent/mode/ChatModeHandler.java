package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.SharedUserMemoryStore;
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
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 纯聊天模式（{@code chat}）处理器：物理剥离构建/Shell/FS 工具，仅保留用户级跨模式长期记忆与多轮上下文。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
public class ChatModeHandler extends AbstractHarnessModeHandler {

    private static final int CHAT_MAX_ITERS = 12;
    private static final String CHAT_SYSTEM_PROMPT = """
            你是一名准确、简洁且乐于助人的 AI 助手，当前处于纯聊天（chat）模式。
            - 你仅拥有当前用户本人的长期记忆工具（memory_save / memory_search / memory_get / session_search）。
            - 当用户告知个人偏好、常用事实、名称或要求记住某些信息时，请及时调用 memory_save 写入 MEMORY.md，便于跨会话与跨模式回忆。
            - 当用户询问历史偏好或此前提供的信息时，请主动调用 memory_search / memory_get 检索记忆。
            - 严格安全规则：严禁尝试读取、猜测或泄露其他用户的任何数据或记忆路径。
            - 当前纯聊天模式没有任何 Shell 执行、文件系统或网站构建工具；若用户要求写应用或跑命令，请礼貌提示切换到「构建应用」模式或基于当前会话派生应用会话。
            """;

    @Autowired
    public ChatModeHandler(
            WebAgentProperties properties,
            ModelFactory modelFactory,
            ObjectProvider<DistributedStore> distributedStoreProvider,
            ObjectProvider<SharedUserMemoryStore> sharedUserMemoryStoreProvider) {
        super(
                properties,
                modelFactory,
                distributedStoreProvider.getIfAvailable(),
                sharedUserMemoryStoreProvider.getIfAvailable());
    }

    public ChatModeHandler(
            WebAgentProperties properties,
            ModelFactory modelFactory,
            DistributedStore distributedStore,
            SharedUserMemoryStore sharedUserMemoryStore) {
        super(properties, modelFactory, distributedStore, sharedUserMemoryStore);
    }

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.CHAT;
    }

    @Override
    protected String systemPrompt() {
        return CHAT_SYSTEM_PROMPT;
    }

    @Override
    protected int maxIters() {
        return CHAT_MAX_ITERS;
    }

    @Override
    public void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady) {
        HarnessAgent agent = getOrCreateAgent();
        RuntimeContext runtimeContext = RuntimeContext.builder()
                .userId(String.valueOf(ctx.userId()))
                .sessionId(ctx.sessionId())
                .build();
        runtimeContext.put(AgentEventMapper.class, ctx.eventMapper());

        Msg inputMsg = Msg.builder()
                .role(MsgRole.USER)
                .textContent(ctx.buildPromptWithOptionalSeed())
                .build();

        AgentRun<AgentEvent> run = agent.prepareRun(List.of(inputMsg), runtimeContext);
        if (onHandleReady != null) {
            onHandleReady.accept(() -> {
                ctx.stopRequested().set(true);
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
