package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 通用用户资源配额主表 {@code user_quota} 持久化对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@TableName("user_quota")
public class UserQuotaPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String resourceCode;

    /**
     * 配额等级：0=无限(UNLIMITED)，1=普通(STANDARD)，2=高级会员(PRO)。
     */
    private Integer quotaTier;

    private Long totalAmount;

    private Long frozenAmount;

    private Long usedAmount;

    private Integer version;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
