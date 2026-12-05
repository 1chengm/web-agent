package com.mcc.webagent.agent.context;

/**
 * 单轮模型推理控制参数（放入 {@code RuntimeContext}，由 {@code TurnOptionsMiddleware} 透传至模型请求体）。
 *
 * @param enableThinking  是否开启深度思考（阿里云百炼 {@code enable_thinking}，默认 {@code true}）
 * @param enableWebSearch 是否开启模型内置联网搜索与 {@code web_fetch} 抓取工具（默认 {@code true}）
 * @author web-agent
 * @since 2026-11-28
 */
public record TurnModelOptions(boolean enableThinking, boolean enableWebSearch) {

    public static final TurnModelOptions DEFAULT = new TurnModelOptions(true, true);

    public static TurnModelOptions of(Boolean enableThinking, Boolean enableWebSearch) {
        boolean thinking = enableThinking == null || enableThinking;
        boolean webSearch = enableWebSearch == null || enableWebSearch;
        return new TurnModelOptions(thinking, webSearch);
    }
}
