package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * 通用用户管理分页响应视图对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserPageVO {

    @Builder.Default
    private List<UserSummaryVO> items = Collections.emptyList();

    private long total;

    private int page;

    private int size;
}
