package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 公开用户信息视图对象（不包含密码哈希等敏感字段）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserVO {

    /**
     * 用户主键 ID。
     */
    private Long id;

    /**
     * 登录用户名。
     */
    private String username;

    /**
     * 头像完整访问 URL（MinIO 公网地址，未设置头像时为 {@code null}）。
     */
    private String avatarUrl;

    /**
     * 仅含 ID 与用户名的便捷构造方法。
     *
     * @param id       用户主键 ID
     * @param username 登录用户名
     */
    public UserVO(Long id, String username) {
        this.id = id;
        this.username = username;
    }
}
