package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 上下文 3 项构成视图对象（系统提示词 / 工具定义 / 对话消息）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ContextBreakdownVO {

    private int systemTokens;

    private int toolsTokens;

    private int messageTokens;
}
