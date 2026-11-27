package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 站点版本本地目录回源落盘参数对象。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class VersionDirParam {

    /**
     * 归属用户主键 ID。
     */
    private Long userId;

    /**
     * 目标站点主键 ID。
     */
    private Long siteId;

    /**
     * 目标版本号。
     */
    private Integer version;

    /**
     * {@code true} 表示不可变源码目录（{@code v{n}-src}），{@code false} 表示构建产物目录（{@code v{n}}）。
     */
    private boolean source;
}
