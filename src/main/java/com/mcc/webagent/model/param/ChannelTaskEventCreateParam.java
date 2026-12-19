package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.util.StringUtils;

/**
 * 写入 IM 分支任务控制面活动事件的参数对象（自带入口完整性校验）。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelTaskEventCreateParam {

    private String channelType;

    private String appId;

    private String chatScope;

    private String externalChatId;

    private Long taskId;

    private Integer taskSeq;

    private String mode;

    private ChannelTaskEventTypeEnum eventType;

    private String actorLabel;

    private String summary;

    public boolean isValid() {
        return StringUtils.hasText(channelType)
                && StringUtils.hasText(chatScope)
                && StringUtils.hasText(externalChatId)
                && taskId != null
                && taskSeq != null
                && eventType != null
                && StringUtils.hasText(summary);
    }
}
