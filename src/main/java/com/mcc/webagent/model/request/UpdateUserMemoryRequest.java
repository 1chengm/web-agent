package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 手动保存用户级长期记忆（{@code MEMORY.md}）请求入参。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
public class UpdateUserMemoryRequest {

    /**
     * 更新后的 {@code MEMORY.md} 完整内容（传空字符串或纯空白表示清空核心记忆）。
     */
    private String content;
}
