package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * RBAC 权限点表 {@code permissions} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@TableName("permissions")
public class PermissionPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String code;

    private String name;

    private String resource;

    private String action;

    private String description;

    @TableLogic(value = "0", delval = "1")
    private Short deleteFlag;

    private OffsetDateTime createdAt;

    private OffsetDateTime updatedAt;
}
