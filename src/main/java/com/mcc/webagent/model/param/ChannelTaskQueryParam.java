package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * {@code channel_task} 表统一查询条件参数对象，收敛至 {@code ChannelTaskManager#buildTaskQueryWrapper}。
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelTaskQueryParam {

    private ChannelTaskWindowParam window;

    private Integer taskSeq;

    private Long conversationId;

    private Boolean archived;

    private String status;

    private boolean orderByUpdatedDesc;

    private boolean orderByTaskSeqDesc;

    private Integer limit;
}
