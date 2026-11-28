package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 删除单条按日归档记忆文件（{@code memory/YYYY-MM-DD.md}）请求入参。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
public class DeleteDailyMemoryRequest {

    /**
     * 目标按日记忆文件名（严格校验 {@code YYYY-MM-DD.md} 格式，禁止路径穿越）。
     */
    private String filename;
}
