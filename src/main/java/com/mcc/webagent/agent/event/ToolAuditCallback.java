package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.ToolCallStatusEnum;

import java.util.Map;

/**
 * 工具调用结束后的审计日志落库回调接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@FunctionalInterface
public interface ToolAuditCallback {

    /**
     * 记录一次已完成的工具调用审计明细。
     *
     * @param source      调用来源智能体标识
     * @param callId      模型分配的工具调用 ID
     * @param toolName    工具名称
     * @param args        工具入参映射表
     * @param status      工具执行状态枚举
     * @param outputChars 原始输出总字符数
     * @param offloaded   输出是否超过内联截断阈值
     * @param exitCode    Shell 类工具退出码（非 Shell 工具可为空）
     * @param costMs      工具执行耗时（毫秒）
     * @param errorMsg    失败错误摘要（成功时为空）
     */
    void record(
            String source,
            String callId,
            String toolName,
            Map<String, Object> args,
            ToolCallStatusEnum status,
            int outputChars,
            boolean offloaded,
            Integer exitCode,
            long costMs,
            String errorMsg);
}
