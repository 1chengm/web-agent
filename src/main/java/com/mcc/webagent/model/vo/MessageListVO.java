package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 游标分页历史消息列表视图对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class MessageListVO {

    /**
     * 按时间正序排列的消息列表。
     */
    private List<MessageVO> items;

    /**
     * 是否还存在更早的历史消息。
     */
    private Boolean hasMore;
}
