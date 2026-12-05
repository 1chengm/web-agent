package com.mcc.webagent.common.enums;

/**
 * IM 渠道确定性指令路由动作枚举（0ms 零额外 LLM 延迟）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public enum ChannelCommandActionEnum {

    /**
     * 反向绑定账号指令（{@code /bind <code>}）。
     */
    BIND,

    /**
     * 查看帮助与指令清单（{@code /help} / {@code 帮助}）。
     */
    HELP,

    /**
     * 重置活跃会话指针开启新对话（{@code /new} / {@code 新对话}）。
     */
    NEW_CHAT,

    /**
     * 开启新的 PPT 生成会话（{@code /ppt <主题>}）。
     */
    START_PPT,

    /**
     * 开启新的 Web 应用构建会话（{@code /web <需求>}，仅私聊开放）。
     */
    START_WEB_APP,

    /**
     * 继续当前 PPT 大纲确认或修改（处于 {@code OUTLINE_DRAFT} 阶段）。
     */
    CONTINUE_PPT_OUTLINE,

    /**
     * 在当前活跃会话中继续对话。
     */
    CONTINUE_CURRENT
}
