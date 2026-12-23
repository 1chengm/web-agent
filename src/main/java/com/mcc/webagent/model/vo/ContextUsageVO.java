package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 会话上下文占用水位视图对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ContextUsageVO {

    private int usedTokens;

    private int contextWindow;

    private ContextBreakdownVO breakdown;
}
