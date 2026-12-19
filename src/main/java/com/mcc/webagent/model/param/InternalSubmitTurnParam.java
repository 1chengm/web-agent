package com.mcc.webagent.model.param;

import com.mcc.webagent.agent.event.TurnCompletionCallback;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 内部通道（IM 网关编排层）提交对话轮次参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InternalSubmitTurnParam {

    /**
     * 会话归属用户 ID（私聊为已绑定用户本人，群聊为系统群服务账号 ID）。
     */
    private Long userId;

    /**
     * 目标会话 ID。
     */
    private Long conversationId;

    /**
     * 原始纯净用户输入文本（不含 {@code [发言人: ...]} 前缀，避免污染历史消息与自动标题）。
     */
    private String content;

    /**
     * 可选模型输入前缀（如群聊 3 级发言人标签 {@code [发言人: 群友#a3f9] }，仅拼接在发给模型的 Prompt 前）。
     */
    private String promptPrefix;

    /**
     * 可选群聊发言人展示标签（用于写入用户消息的可选 {@code sender} 元数据块）。
     */
    private String senderLabel;

    /**
     * 可选来源渠道编码（如 {@code feishu} / {@code qq_bot}）。
     */
    private String senderChannel;

    /**
     * 是否开启模型深度思考（默认 {@code true}）。
     */
    private Boolean enableThinking;

    /**
     * 是否开启联网搜索（默认 {@code true}）。
     */
    private Boolean enableWebSearch;

    /**
     * 轮次终态完成异步回调（可选）。
     */
    private TurnCompletionCallback completionCallback;

    /**
     * 可选 IM 聊天窗口定位参数（供 IM 主干 {@code CHAT} 挂载只读任务观测工具，严禁跨窗口越权访问）。
     */
    private ChannelTaskWindowParam channelWindow;

    /**
     * 本轮随 IM 消息入站并已归档至 MinIO 的附件产物 ID 列表（可选）。
     */
    private java.util.List<Long> attachmentIds;
}
