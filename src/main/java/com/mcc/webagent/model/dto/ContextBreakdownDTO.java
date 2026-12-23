package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单轮上下文 3 项构成持久化与传输对象（严格对标 DSH：系统提示词 / 工具定义 / 对话消息）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ContextBreakdownDTO {

    private int systemTokens;

    private int toolsTokens;

    private int messageTokens;
}
