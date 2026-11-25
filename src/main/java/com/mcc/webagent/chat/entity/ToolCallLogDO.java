package com.mcc.webagent.chat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.mcc.webagent.common.PgJsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.Map;

/**
 * 工具调用审计日志表 {@code tool_call_log} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@TableName(value = "tool_call_log", autoResultMap = true)
public class ToolCallLogDO {

    /**
     * 审计日志主键 ID。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 关联轮次 ID。
     */
    private Long turnId;

    /**
     * 关联会话 ID。
     */
    private Long conversationId;

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * 发起调用的智能体来源标识。
     */
    private String source;

    /**
     * 模型分配的工具调用唯一 ID。
     */
    private String callId;

    /**
     * 被调用的工具名称。
     */
    private String toolName;

    /**
     * 工具调用入参（JSONB 存储）。
     */
    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private Map<String, Object> args;

    /**
     * 工具审计状态（SUCCESS / ERROR / TIMEOUT）。
     */
    private String status;

    /**
     * 工具输出总字符数。
     */
    private Integer outputChars;

    /**
     * 输出是否超过内联长度限制而被转存。
     */
    private Boolean offloaded;

    /**
     * Shell 执行类工具的进程退出码。
     */
    private Integer exitCode;

    /**
     * 工具执行耗时（毫秒）。
     */
    private Long costMs;

    /**
     * 执行失败时的错误摘要。
     */
    private String errorMsg;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;
}
