package com.mcc.webagent.common.enums;

/**
 * 结构化消息块类型枚举（对应 {@code chat_message.blocks} 中的 {@code type} 字段）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum MessageBlockTypeEnum {

    /**
     * 用户或助手正文文本块。
     */
    TEXT("text"),

    /**
     * 推理思考过程文本块。
     */
    THINKING("thinking"),

    /**
     * 阶段性进度或状态提示块。
     */
    STATUS("status"),

    /**
     * 工具调用块（执行结束后合并结果字段）。
     */
    TOOL_CALL("tool_call"),

    /**
     * 独立工具执行结果块。
     */
    TOOL_RESULT("tool_result"),

    /**
     * 产物预览卡片块。
     */
    ARTIFACT("artifact"),

    /**
     * 用户在画布中可视化点选的元素/块定位胶囊集合（供历史展示与 {@code editLastTurn} 自动继承）。
     */
    SELECTION("selection"),

    /**
     * 用户在本轮上传挂载的附件清单块（供历史对话气泡展示与 {@code editLastTurn} 自动继承）。
     */
    ATTACHMENT("attachment"),

    /**
     * IM 群聊发言人轻量元数据块（记录发言人展示标签与来源渠道，不污染正文内容）。
     */
    SENDER("sender");

    private final String code;

    MessageBlockTypeEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean matches(Object value) {
        return value != null && code.equals(String.valueOf(value));
    }
}
