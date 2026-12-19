package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * {@code artifact} 表统一查询条件参数对象，收敛至 {@code ArtifactManager#buildQueryWrapper} 统一拼装 SQL 条件。
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ArtifactQueryParam {

    private Long id;

    private List<Long> ids;

    private Long userId;

    private Long conversationId;

    private Long siteId;

    private Long turnId;

    private String kind;

    private List<String> kinds;

    private String status;

    private List<String> statuses;

    /**
     * 按主键排序方向：{@code true} 为升序，{@code false} 为降序，{@code null} 不显式排序。
     */
    private Boolean orderByIdAsc;

    private Integer limit;
}
