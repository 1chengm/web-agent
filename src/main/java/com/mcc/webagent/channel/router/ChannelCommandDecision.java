package com.mcc.webagent.channel.router;

import com.mcc.webagent.common.enums.ChannelCommandActionEnum;

/**
 * 确定性 IM 指令路由决策结果载体（0ms 零额外 LLM 延迟）。
 *
 * @param action   识别出的指令动作枚举
 * @param argument 剥离指令前缀后的核心参数（如绑定码、PPT 主题、Web 需求；非指令时为原文）
 * @param rawText  规范化去首尾空白后的原始文本
 * @author web-agent
 * @since 2026-12-05
 */
public record ChannelCommandDecision(
        ChannelCommandActionEnum action,
        String argument,
        String rawText) {
}
