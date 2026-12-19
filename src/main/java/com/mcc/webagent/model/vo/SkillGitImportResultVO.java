package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 从 Git 仓库一步式导入 Skill 的结构化结果视图对象。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkillGitImportResultVO {

    private String repoUrl;
    private String branch;
    private int discoveredCount;
    private List<ImportedItem> imported;
    private List<SkippedItem> skipped;
    private List<BlockedItem> blocked;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ImportedItem {
        private String name;
        private String scanVerdict;
        private int resourceCount;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkippedItem {
        private String name;
        private String reason;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BlockedItem {
        private String name;
        private String scanVerdict;
        private List<SkillScanFindingVO> findings;
    }
}
