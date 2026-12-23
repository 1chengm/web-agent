package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.mcc.webagent.config.PgJsonbTypeHandler;
import com.mcc.webagent.model.dto.TurnTelemetryDTO;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 对话轮次表 {@code chat_turn} 数据持久化对象（冷热分离：6 聚合标量 + 回滚标记 + 强类型 {@code telemetry jsonb}）。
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
     * 聚合后的输入 Token 消耗量（含缓存读/写子集）。
     */
    private Integer promptTokens;

    /**
     * 聚合后的输出 Token 消耗量（含思考子集）。
     */
    private Integer completionTokens;

    /**
     * 缓存读取 Token（{@code promptTokens} 子集）。
     */
    private Integer cachedTokens;

    /**
     * 缓存写入 Token（{@code promptTokens} 子集）。
     */
    private Integer cacheCreationTokens;

    /**
     * 思考推理 Token（{@code completionTokens} 子集）。
     */
    private Integer reasoningTokens;

    /**
     * 本轮模型推理步数。
     */
    private Integer stepCount;

    /**
     * 是否已被 {@code edit-last} 回滚（每日账本保留，会话上下文锚点跳过）。
     */
    private Boolean rewound;

    /**
     * 强类型单轮遥测与上下文快照（JSONB 存储）。
     */
    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private TurnTelemetryDTO telemetry;

    /**
     * 本轮总耗时（毫秒）。
     */
    private Long elapsedMs;

    /**
     * 异常终止时的错误码。
     */
    private String errorCode;

    /**
     * 本轮执行前 AgentScope {@code AgentState.getContext().size()} 水位（专供 {@code edit-last} 精确切片回滚）。
     */
    private Integer beforeContextSize;

    /**
     * 本轮执行后 AgentScope {@code AgentState.getContext().size()} 水位（专供 {@code fork} 精确切片克隆）。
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
