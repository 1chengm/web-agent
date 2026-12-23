package com.mcc.webagent.agent.context;

import com.mcc.webagent.common.enums.ModelProtocolEnum;

/**
 * 单轮模型推理控制参数（放入 {@code RuntimeContext}，由 {@code TurnOptionsMiddleware} 按协议透传至模型请求体）。
 *
 * @param enableThinking   是否开启深度思考（默认 {@code true}）
 * @param enableWebSearch  是否开启联网搜索与 {@code web_fetch} 抓取工具（默认 {@code true}）
 * @param protocol         目标模型协议（{@code OPENAI_COMPAT} / {@code ANTHROPIC}）
 * @param platformManaged  是否为平台托管默认模型（决定是否允许注入百炼私有 body 参数）
 * @param supportsThinking 目标模型是否声明支持思考模式
 * @author web-agent
 * @since 2026-11-28
 */
public record TurnModelOptions(
        boolean enableThinking,
        boolean enableWebSearch,
        ModelProtocolEnum protocol,
        boolean platformManaged,
        boolean supportsThinking) {

    public static final TurnModelOptions DEFAULT = new TurnModelOptions(
            true, true, ModelProtocolEnum.OPENAI_COMPAT, true, true);

    public TurnModelOptions(boolean enableThinking, boolean enableWebSearch) {
        this(enableThinking, enableWebSearch, ModelProtocolEnum.OPENAI_COMPAT, true, true);
    }

    public TurnModelOptions {
        protocol = protocol != null ? protocol : ModelProtocolEnum.OPENAI_COMPAT;
    }

    public static TurnModelOptions of(Boolean enableThinking, Boolean enableWebSearch) {
        boolean thinking = enableThinking == null || enableThinking;
        boolean webSearch = enableWebSearch == null || enableWebSearch;
        return new TurnModelOptions(thinking, webSearch);
    }
}
