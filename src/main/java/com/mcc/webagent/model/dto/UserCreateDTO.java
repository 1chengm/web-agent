package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 新建用户账号传输对象（DTO），字段名与 {@link com.mcc.webagent.model.po.UserPO} 对齐，
 * 统一由 {@link com.mcc.webagent.manager.UserAccountManager} 完成属性拷贝、入库与默认角色赋权。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserCreateDTO {

    private String email;

    private Boolean emailVerified;

    private String phone;

    private Boolean phoneVerified;

    private String passwordHash;

    private String nickname;

    private String avatarUrl;
}
