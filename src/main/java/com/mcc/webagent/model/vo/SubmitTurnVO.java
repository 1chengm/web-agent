package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 提交对话轮次受理响应视图对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SubmitTurnVO {

    /**
     * 新创建的轮次 ID。
     */
    private Long turnId;

    /**
     * 轮次初始状态编码。
     */
    private String status;
}
