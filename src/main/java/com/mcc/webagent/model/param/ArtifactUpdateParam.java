package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * {@code artifact} 表统一更新参数对象，收敛至 {@code ArtifactManager#buildUpdateWrapper} 统一拼装局部更新条件。
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ArtifactUpdateParam {

    /**
     * 更新定位条件（至少指定 id / ids / conversationId 之一）。
     */
    private Long id;

    private List<Long> ids;

    private Long matchUserId;

    private Long matchConversationId;

    private boolean matchConversationIdIsNull;

    private String matchKind;

    /**
     * 待更新目标字段（非空生效）。
     */
    private Long conversationId;

    private String status;

    private String title;

    private String bucket;

    private String objectKey;

    private String filename;

    private String contentType;

    private Long sizeBytes;

    private String sha256;

    private Map<String, Object> meta;
}
