package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 角色-权限关联表 {@code role_permissions} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@TableName("role_permissions")
public class RolePermissionPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long roleId;

    private Long permissionId;

    @TableLogic(value = "0", delval = "1")
    private Short deleteFlag;

    private OffsetDateTime createdAt;

    private OffsetDateTime updatedAt;
}
