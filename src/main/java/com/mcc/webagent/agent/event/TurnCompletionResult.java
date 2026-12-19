package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 内部轮次执行终态回调结果载体（仅基于本轮 {@code blocks} 扫描提取产物状态，杜绝跨轮误发旧产物）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public record TurnCompletionResult(
        Long conversationId,
        Long turnId,
        AgentModeEnum mode,
        TurnStatusEnum finalStatus,
        String errorCode,
        String assistantText,
        Long builtSiteIdInTurn,
        Integer builtSiteVersionInTurn,
        Long pptArtifactIdInTurn,
        String pptStageInTurn,
        List<PublishedWorkspaceFile> publishedWorkspaceFilesInTurn) {

    public record PublishedWorkspaceFile(
            Long artifactId,
            String title,
            String filename,
            String contentType,
            Long sizeBytes) {
    }

    public TurnCompletionResult {
        publishedWorkspaceFilesInTurn = publishedWorkspaceFilesInTurn != null
                ? List.copyOf(publishedWorkspaceFilesInTurn)
                : Collections.emptyList();
    }

    public TurnCompletionResult(
            Long conversationId,
            Long turnId,
            AgentModeEnum mode,
            TurnStatusEnum finalStatus,
            String errorCode,
            String assistantText,
            Long builtSiteIdInTurn,
            Integer builtSiteVersionInTurn,
            Long pptArtifactIdInTurn,
            String pptStageInTurn) {
        this(conversationId, turnId, mode, finalStatus, errorCode, assistantText,
                builtSiteIdInTurn, builtSiteVersionInTurn, pptArtifactIdInTurn, pptStageInTurn,
                Collections.emptyList());
    }

    /**
     * 仅扫描本轮 {@code blocks} 快照提取正文与本轮新产出的站点、PPT 及工作区文件产物标识。
     */
    public static TurnCompletionResult fromBlocks(
            Long conversationId,
            Long turnId,
            AgentModeEnum mode,
            TurnStatusEnum finalStatus,
            String errorCode,
            List<Map<String, Object>> blocks) {

        StringBuilder mainText = new StringBuilder();
        StringBuilder fallbackText = new StringBuilder();
        Long builtSiteId = null;
        Integer builtSiteVersion = null;
        Long pptArtifactId = null;
        String pptStage = null;
        List<PublishedWorkspaceFile> workspaceFiles = new ArrayList<>();

        if (blocks != null) {
            for (Map<String, Object> block : blocks) {
                if (block == null) {
                    continue;
                }
                Object typeObj = block.get("type");
                if (MessageBlockTypeEnum.TEXT.matches(typeObj)) {
                    String text = block.get("text") != null ? String.valueOf(block.get("text")) : "";
                    if (!text.isEmpty()) {
                        String source = block.get("source") != null ? String.valueOf(block.get("source")) : null;
                        if (source == null || source.isBlank() || EventSourceEnum.MAIN.matches(source)) {
                            mainText.append(text);
                        }
                        fallbackText.append(text);
                    }
                    continue;
                }
                if (!MessageBlockTypeEnum.ARTIFACT.matches(typeObj)) {
                    continue;
                }
                String kind = block.get("kind") != null ? String.valueOf(block.get("kind")).trim() : "";
                String status = block.get("status") != null
                        ? String.valueOf(block.get("status")).trim().toLowerCase(Locale.ROOT)
                        : "";
                Map<?, ?> meta = block.get("meta") instanceof Map<?, ?> m ? m : null;

                if (ArtifactKindEnum.WEB_APP.getCode().equalsIgnoreCase(kind)
                        && ArtifactStatusEnum.READY.getStreamCode().equals(status)) {
                    Long siteId = firstNonNull(parseLongOrNull(block.get("siteId")),
                            meta != null ? parseLongOrNull(meta.get("siteId")) : null);
                    Integer version = firstNonNull(parseIntOrNull(block.get("version")),
                            meta != null ? parseIntOrNull(meta.get("version")) : null);
                    if (siteId != null) {
                        builtSiteId = siteId;
                    }
                    if (version != null) {
                        builtSiteVersion = version;
                    }
                } else if (ArtifactKindEnum.WORKSPACE_FILE.getCode().equalsIgnoreCase(kind)
                        && ArtifactStatusEnum.READY.getStreamCode().equals(status)) {
                    Long artifactId = parseLongOrNull(block.get("artifactId"));
                    if (artifactId != null && artifactId > 0L) {
                        String title = block.get("title") != null ? String.valueOf(block.get("title")) : null;
                        String filename = meta != null && meta.get("filename") != null
                                ? String.valueOf(meta.get("filename")) : title;
                        String contentType = meta != null && meta.get("contentType") != null
                                ? String.valueOf(meta.get("contentType")) : null;
                        Long sizeBytes = meta != null ? parseLongOrNull(meta.get("sizeBytes")) : null;
                        workspaceFiles.add(new PublishedWorkspaceFile(artifactId, title, filename, contentType, sizeBytes));
                    }
                } else if (ArtifactKindEnum.PPT.getCode().equalsIgnoreCase(kind)) {
                    String metaStage = meta != null && meta.get("stage") != null
                            ? String.valueOf(meta.get("stage")).trim().toLowerCase(Locale.ROOT)
                            : "";
                    Long artifactId = parseLongOrNull(block.get("artifactId"));
                    if ("ready".equals(metaStage) || ArtifactStatusEnum.READY.getStreamCode().equals(status)) {
                        pptStage = "ready";
                        pptArtifactId = artifactId;
                    } else if ("outline".equals(metaStage)) {
                        pptStage = "outline";
                        pptArtifactId = artifactId;
                    }
                }
            }
        }

        String assistantText = !mainText.isEmpty() ? mainText.toString().trim() : fallbackText.toString().trim();
        return new TurnCompletionResult(
                conversationId, turnId, mode, finalStatus, errorCode,
                assistantText, builtSiteId, builtSiteVersion, pptArtifactId, pptStage, workspaceFiles);
    }

    private static <T> T firstNonNull(T first, T second) {
        return first != null ? first : second;
    }

    private static Long parseLongOrNull(Object raw) {
        if (raw instanceof Number n) {
            return n.longValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Integer parseIntOrNull(Object raw) {
        if (raw instanceof Number n) {
            return n.intValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
