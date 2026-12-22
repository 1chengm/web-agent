package com.mcc.webagent.agent.model;

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 非思考模型装饰器（用于上下文压缩摘要与后台长期记忆提炼）：
 * <ol>
 *   <li>请求侧强制合并 {@code enable_thinking=false} 与 {@code enable_search=false}，避免网关默认开启思考模式；</li>
 *   <li>响应侧流式剔除所有 {@link ThinkingBlock}，防止 {@code ConversationCompactor$SummaryCollection} 将思考块判为非文本而拒收摘要。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-23
 */
public class NonThinkingModelDecorator implements Model {

    private static final GenerateOptions NON_THINKING_OPTIONS = GenerateOptions.builder()
            .additionalBodyParam("enable_thinking", Boolean.FALSE)
            .additionalBodyParam("enable_search", Boolean.FALSE)
            .build();

    private final Model delegate;

    public NonThinkingModelDecorator(Model delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate model must not be null");
    }

    public Model getDelegate() {
        return delegate;
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        GenerateOptions merged = GenerateOptions.mergeOptions(NON_THINKING_OPTIONS, options);
        return delegate.stream(messages, tools, merged)
                .handle((response, sink) -> {
                    ChatResponse sanitized = stripThinkingBlocks(response);
                    if (sanitized != null) {
                        sink.next(sanitized);
                    }
                });
    }

    @Override
    public String getModelName() {
        return delegate.getModelName();
    }

    @Override
    public boolean supportsNativeStructuredOutput() {
        return delegate.supportsNativeStructuredOutput();
    }

    @Override
    public boolean supportsNativeStructuredOutputWithTools() {
        return delegate.supportsNativeStructuredOutputWithTools();
    }

    @Override
    public boolean supportsToolChoiceSpecific() {
        return delegate.supportsToolChoiceSpecific();
    }

    @Override
    public int getContextWindowSize() {
        return delegate.getContextWindowSize();
    }

    static ChatResponse stripThinkingBlocks(ChatResponse response) {
        if (response == null) {
            return null;
        }
        List<ContentBlock> blocks = response.getContent();
        if (blocks == null || blocks.isEmpty()) {
            return response;
        }
        boolean hasThinking = false;
        for (ContentBlock block : blocks) {
            if (block instanceof ThinkingBlock) {
                hasThinking = true;
                break;
            }
        }
        if (!hasThinking) {
            return response;
        }

        List<ContentBlock> filtered = new ArrayList<>(blocks.size());
        for (ContentBlock block : blocks) {
            if (!(block instanceof ThinkingBlock)) {
                filtered.add(block);
            }
        }
        boolean hasFinishReason = response.getFinishReason() != null && !response.getFinishReason().isBlank();
        if (filtered.isEmpty() && !hasFinishReason && response.getUsage() == null) {
            return null;
        }
        return ChatResponse.builder()
                .id(response.getId())
                .content(filtered)
                .usage(response.getUsage())
                .metadata(response.getMetadata())
                .finishReason(response.getFinishReason())
                .build();
    }
}
