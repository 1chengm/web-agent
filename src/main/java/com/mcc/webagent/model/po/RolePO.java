package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * RBAC 角色表 {@code roles} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@TableName("roles")
public class RolePO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String code;

    private String name;

    private String description;

    /**
     * 角色状态（1-启用，0-停用）。
     */
    private Short status;

    @TableLogic(value = "0", delval = "1")
    private Short deleteFlag;

    private OffsetDateTime createdAt;

    private OffsetDateTime updatedAt;
}
