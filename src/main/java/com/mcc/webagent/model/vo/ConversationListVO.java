package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 分页会话列表视图对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ConversationListVO {

    /**
     * 按最近活跃时间倒序排列的当前页会话列表。
     */
    private List<ConversationVO> items;

    /**
     * 当前用户未删除会话总条数。
     */
    private Long total;
}
