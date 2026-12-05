package com.mcc.webagent.agent.event;

/**
 * 内部轮次终态完成回调接口（用于 IM 入站编排层在轮次落库结束后异步向飞书/QQ 回推结果）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@FunctionalInterface
public interface TurnCompletionCallback {

    /**
     * 在轮次终态落库后触发（调用方会吞掉回调异常并记日志，不影响轮次终态）。
     *
     * @param result 本轮执行与产物提取结果
     */
    void onComplete(TurnCompletionResult result);
}
