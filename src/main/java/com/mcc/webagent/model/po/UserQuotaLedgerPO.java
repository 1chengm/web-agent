package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 通用用户资源配额不可变流水账本表 {@code user_quota_ledger} 持久化对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@TableName("user_quota_ledger")
public class UserQuotaLedgerPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String resourceCode;

    private String bizNo;

    private String freezeBizNo;

    private String actionType;

    private Long amount;

    private Long releasedFrozen;

    private Long availableAfter;

    private String remark;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
