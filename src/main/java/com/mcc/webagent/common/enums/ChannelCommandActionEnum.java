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
     * 查看当前聊天窗口内的活跃任务账本列表（{@code /tasks} / {@code 任务列表}）。
     */
    LIST_TASKS,

    /**
     * 开启新的 PPT 生成会话（{@code /ppt <主题>}）。
     */
    START_PPT,

    /**
     * 开启新的 Web 应用构建会话（{@code /web <需求>}，私聊与群内已绑定成员开放）。
     */
    START_WEB_APP,

    /**
     * 一键发布当前活跃 Web 应用会话的预览版本（{@code /web publish [v版本号]} / {@code /publish [v版本号]}）。
     */
    PUBLISH_WEB_APP,

    /**
     * 继续当前 PPT 大纲确认或修改（处于 {@code OUTLINE_DRAFT} 阶段）。
     */
    CONTINUE_PPT_OUTLINE,

    /**
     * 在当前活跃会话中继续对话。
     */
    CONTINUE_CURRENT
}
