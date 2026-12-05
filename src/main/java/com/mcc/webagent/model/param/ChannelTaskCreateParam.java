package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 新建 IM 窗口任务卡参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelTaskCreateParam {

    private String channelType;

    private String appId;

    private String chatScope;

    private String externalChatId;

    private Long ownerUserId;

    private String creatorExternalUid;

    private String creatorLabel;

    private String mode;

    private Long conversationId;

    private String title;

    private String status;

    private String latestSummary;

    private String publicUrl;

    private Long lastTrunkMsgId;
}
