package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.mcc.webagent.config.PgJsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.Map;

/**
 * 对话轮次表 {@code chat_turn} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@TableName(value = "chat_turn", autoResultMap = true)
public class ChatTurnPO {

    /**
     * 轮次主键 ID。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属会话 ID。
     */
    private Long conversationId;

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * 会话模式编码。
     */
    private String mode;

    /**
     * 轮次生命周期状态（RUNNING / WAITING_INPUT / DONE / STOPPED / ERROR）。
     */
    private String status;

    /**
     * 已发送的最大 SSE 事件序号。
     */
    private Integer lastSeq;

    /**
     * 主对话模型标识。
     */
    private String modelId;

    /**
     * 聚合后的输入 Token 消耗量。
     */
    private Integer promptTokens;

    /**
     * 聚合后的输出 Token 消耗量。
     */
    private Integer completionTokens;

    /**
     * 按模型槽位拆分的 Token 明细（JSONB 存储）。
     */
    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private Map<String, Object> usageDetail;

    /**
     * 本轮累计执行的工具调用次数。
     */
    private Integer toolCallCount;

    /**
     * 本轮总耗时（毫秒）。
     */
    private Long elapsedMs;

    /**
     * 异常终止时的错误码。
     */
    private String errorCode;

    /**
     * 本轮执行前 AgentScope {@code AgentState.getContext().size()} 上下文水位。
     */
    private Integer beforeContextSize;

    /**
     * 本轮执行后 AgentScope {@code AgentState.getContext().size()} 上下文水位。
     */
    private Integer afterContextSize;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;

    /**
     * 终态完成时间。
     */
    private OffsetDateTime finishedAt;
}
