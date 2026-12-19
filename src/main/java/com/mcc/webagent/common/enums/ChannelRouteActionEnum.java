package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * IM 渠道统一路由动作枚举（覆盖 0ms 扁平斜杠指令、显式 {@code #编号}、唯一大纲确认与 Slow Path 轻量 LLM 意图分类）。
 *
 * @author web-agent
 * @since 2026-12-06
 */
public enum ChannelRouteActionEnum {

    /** 账号绑定（{@code /bind <8位绑定码>}） */
    BIND("BIND", null, null),

    /** 帮助说明（{@code /help} 或空消息） */
    HELP("HELP", null, null),

    /** 开启全新对话并归档当前窗口任务卡（{@code /new}） */
    NEW_CHAT("NEW_CHAT", null, null),

    /** 查看当前聊天窗口近期活跃任务列表（{@code /tasks}） */
    LIST_TASKS("LIST_TASKS", null, null),

    /** 派生全新 PPT 分支任务（{@code /ppt <主题>} 或自然语言新建） */
    START_PPT("START_PPT", "群聊 /ppt 功能", "生成演示文稿"),

    /** 派生全新 Task 分支任务（{@code /task <需求>}、自然语言建站/命中 Skill 或携带待处理附件） */
    START_TASK("START_TASK", "群聊 /task 功能", "执行任务或构建网页应用"),

    /** 续接指定 {@code #seq} 任务（显式 {@code #编号}、唯一近期大纲确认或 LLM 指定） */
    CONTINUE_TASK("CONTINUE_TASK", "群聊任务协作", "继续编辑任务"),

    /** 发布网页应用并回传公开链接（{@code /publish [#seq]}、{@code #seq 发布} 或 LLM 指定） */
    PUBLISH_WEB_APP("PUBLISH_WEB_APP", "群聊网页应用发布", "发布网页应用"),

    /** 打断/停止正在运行中的任务（{@code /stop [#seq]}、{@code #seq 停止} 或 LLM 指定） */
    STOP_TASK("STOP_TASK", "群聊任务停止", "停止任务"),

    /** 存在多个同类型候选任务且指代含糊，需向用户简短反问确认 */
    CLARIFY("CLARIFY", null, null),

    /** 留在常驻主干 {@code CHAT} 会话直接对话 */
    DIRECT_CHAT("DIRECT_CHAT", null, null);

    private final String code;
    private final String groupFeatureName;
    private final String groupActionDesc;

    ChannelRouteActionEnum(String code, String groupFeatureName, String groupActionDesc) {
        this.code = code;
        this.groupFeatureName = groupFeatureName;
        this.groupActionDesc = groupActionDesc;
    }

    public String getCode() {
        return code;
    }

    public boolean requiresBoundUserInGroup() {
        return groupFeatureName != null;
    }

    public String getGroupFeatureName() {
        return groupFeatureName;
    }

    public String getGroupActionDesc() {
        return groupActionDesc;
    }

    public boolean matches(String value) {
        return value != null && code.equalsIgnoreCase(value.trim());
    }

    public static Optional<ChannelRouteActionEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (ChannelRouteActionEnum item : values()) {
            if (item.code.equals(normalized)) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }
}
