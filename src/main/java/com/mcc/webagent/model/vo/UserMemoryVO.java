package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * 当前用户的 User 级长期记忆视图（跨聊天 / 构建应用 / PPT 模式共享）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserMemoryVO {

    /**
     * 核心长期记忆（{@code MEMORY.md}）Markdown 原文。
     */
    private String content;

    /**
     * 单次保存允许的最大字符数上限。
     */
    private int maxChars;

    /**
     * 核心记忆最后修改时间（ISO-8601 字符串，未创建时为 null）。
     */
    private String updatedAt;

    /**
     * 系统自动归档的按日记忆文件清单（{@code memory/YYYY-MM-DD.md}，按日期倒序）。
     */
    private List<DailyMemoryItem> dailyFiles = Collections.emptyList();

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DailyMemoryItem {

        /**
         * 文件名（如 {@code 2026-11-28.md}）。
         */
        private String filename;

        /**
         * 日期展示标签（如 {@code 2026-11-28}）。
         */
        private String date;

        /**
         * 文件正文内容。
         */
        private String content;

        /**
         * 最后更新时间（ISO-8601 字符串）。
         */
        private String updatedAt;
    }
}
