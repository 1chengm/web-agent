package com.mcc.webagent.strategy.channel.delivery;

import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.util.ArtifactDownloadSignUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.vo.PublishResultVO;
import com.mcc.webagent.service.ArtifactService;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 通用 Task 工作模式（{@code TASK}）IM 终态多产物交付策略：
 * 单轮内同时支持两种产物交付：
 * <ol>
 *   <li>Vue 网页应用（{@code builtSiteVersionInTurn != null}）：自动一步发布为免登公开版本并回传访问链接，记录 {@code PUBLISHED}；</li>
 *   <li>工作区交付文件（{@code publishedWorkspaceFilesInTurn} 非空）：支持飞书直传文件或 QQ 公网 HMAC 签名 URL 上传，并附带免登签名下载直链，记录 {@code FILES_READY}。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskDeliveryStrategy implements ChannelDeliveryStrategy {

    private final WebAgentProperties properties;
    private final JwtUtils jwtUtils;
    private final ArtifactService artifactService;
    private final PublishService publishService;
    private final ChannelTaskManager channelTaskManager;
    private final ChannelAdapterExecutor adapterExecutor;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.TASK;
    }

    @Override
    public void deliver(ChannelDeliveryContext ctx) {
        TurnCompletionResult result = ctx.getResult();
        ChannelTaskPO task = ctx.getTask();
        boolean hasWebApp = result.builtSiteVersionInTurn() != null;
        List<TurnCompletionResult.PublishedWorkspaceFile> files = result.publishedWorkspaceFilesInTurn();
        boolean hasFiles = files != null && !files.isEmpty();

        String baseText = StringUtils.hasText(result.assistantText())
                ? result.assistantText()
                : (hasWebApp ? "网页应用已构建完成。" : (hasFiles ? "任务文件已生成。" : "任务已处理完成。"));

        if (!hasWebApp && !hasFiles) {
            adapterExecutor.replyText(ctx.getInbound(), baseText);
            return;
        }

        String publicBaseUrl = properties.getChannel().resolvePublicBaseUrl();
        String seqTag = (task != null && task.getTaskSeq() != null) ? ("【任务 #" + task.getTaskSeq() + "】") : "";
        StringBuilder replyBuf = new StringBuilder(baseText);

        List<String> fileLinkLines = new ArrayList<>();
        String firstSignedUrl = null;
        if (hasFiles) {
            String secret = ArtifactDownloadSignUtils.resolveEffectiveSecret(
                    properties.getChannel().getDownloadSignSecret(),
                    jwtUtils.getEffectiveSecretRaw());
            for (TurnCompletionResult.PublishedWorkspaceFile file : files) {
                String filename = StringUtils.hasText(file.filename())
                        ? file.filename().trim()
                        : ("file-" + file.artifactId());
                String signedUrl = ArtifactDownloadSignUtils.buildPublicDownloadUrl(
                        publicBaseUrl,
                        file.artifactId(),
                        filename,
                        properties.getChannel().getDownloadSignTtlSeconds(),
                        secret);
                if (firstSignedUrl == null) {
                    firstSignedUrl = signedUrl;
                }
                sendFileBestEffort(ctx, file, filename, signedUrl);
                fileLinkLines.add("• " + filename + "：" + signedUrl);
            }
            replyBuf.append("\n\n").append(seqTag).append("已生成 ").append(files.size()).append(" 个文件：\n")
                    .append(String.join("\n", fileLinkLines));
            if (!ctx.isGroup() && result.conversationId() != null) {
                replyBuf.append("\n工作台在线预览：").append(publicBaseUrl).append("/c/").append(result.conversationId());
            }
        }

        String publishedUrl = null;
        Integer publishedVersion = result.builtSiteVersionInTurn();
        if (hasWebApp) {
            Long ownerUserId = task != null ? task.getOwnerUserId() : null;
            if (ownerUserId != null && result.builtSiteIdInTurn() != null) {
                try {
                    PublishResultVO published = publishService.publish(
                            new SiteVersionParam(ownerUserId, result.builtSiteIdInTurn(), null));
                    publishedUrl = toAbsolutePublicUrl(publicBaseUrl, published.getPublishUrl());
                    if (published.getCurrentVersion() != null) {
                        publishedVersion = published.getCurrentVersion();
                    }
                } catch (Exception e) {
                    log.warn("IM 网页应用自动发布失败（已降级仅回传构建结果）：siteId={}, error={}",
                            result.builtSiteIdInTurn(), e.getMessage());
                }
            }
            if (StringUtils.hasText(publishedUrl)) {
                replyBuf.append("\n\n").append(seqTag).append("网页应用 v").append(publishedVersion)
                        .append(" 已自动发布！\n公开访问链接：").append(publishedUrl);
                if (!ctx.isGroup() && result.conversationId() != null) {
                    replyBuf.append("\n工作台管理与编辑：").append(publicBaseUrl).append("/c/").append(result.conversationId());
                }
            } else {
                replyBuf.append("\n\n").append(seqTag).append("网页应用 v").append(publishedVersion).append(" 已构建完成。");
                if (!ctx.isGroup() && result.conversationId() != null) {
                    replyBuf.append("\n工作台查看与发布：").append(publicBaseUrl).append("/c/").append(result.conversationId());
                }
            }
        }

        adapterExecutor.replyText(ctx.getInbound(), replyBuf.toString());

        String briefHighlight = extractCompactSnippet(baseText, 64);
        if (hasFiles) {
            String fileSummary = "已交付 " + files.size() + " 个工作区文件（"
                    + files.stream().map(f -> StringUtils.hasText(f.filename()) ? f.filename() : String.valueOf(f.artifactId()))
                    .limit(3).reduce((a, b) -> a + "、" + b).orElse("")
                    + "）";
            ChannelTaskStatusEnum nextStatus = hasWebApp && StringUtils.hasText(publishedUrl)
                    ? ChannelTaskStatusEnum.PUBLISHED : ChannelTaskStatusEnum.READY;
            channelTaskManager.recordMilestone(task, ChannelTaskUpdateParam.builder()
                    .conversationId(result.conversationId())
                    .status(nextStatus.getCode())
                    .latestSummary(fileSummary)
                    .publicUrl(firstSignedUrl)
                    .eventType(ChannelTaskEventTypeEnum.FILES_READY)
                    .build());
        }
        if (hasWebApp) {
            boolean autoPublished = StringUtils.hasText(publishedUrl);
            String summary = autoPublished
                    ? ("网页应用 v" + publishedVersion + " 已发布" + (StringUtils.hasText(briefHighlight) ? "：" + briefHighlight : ""))
                    : ("网页应用 v" + publishedVersion + " 已就绪" + (StringUtils.hasText(briefHighlight) ? "：" + briefHighlight : ""));
            channelTaskManager.recordMilestone(task, ChannelTaskUpdateParam.builder()
                    .conversationId(result.conversationId())
                    .status(autoPublished ? ChannelTaskStatusEnum.PUBLISHED.getCode() : ChannelTaskStatusEnum.READY.getCode())
                    .latestSummary(summary)
                    .publicUrl(publishedUrl)
                    .eventType(autoPublished ? ChannelTaskEventTypeEnum.PUBLISHED : ChannelTaskEventTypeEnum.PREVIEW_READY)
                    .build());
        }

        log.info("IM Task 多产物交付完成：channel={}, convId={}, taskSeq={}, webVersion={}, fileCount={}",
                ctx.getInbound().getChannelType().getCode(), result.conversationId(),
                task != null ? task.getTaskSeq() : null,
                result.builtSiteVersionInTurn(),
                files != null ? files.size() : 0);
    }

    private void sendFileBestEffort(
            ChannelDeliveryContext ctx,
            TurnCompletionResult.PublishedWorkspaceFile file,
            String filename,
            String signedUrl) {
        ChannelAdapterStrategy adapter = adapterExecutor.findStrategy(ctx.getInbound().getChannelType()).orElse(null);
        if (adapter == null) {
            return;
        }
        boolean prefersUrl = adapter.prefersPublicFileUrl(signedUrl);
        byte[] fileBytes = null;
        String contentType = StringUtils.hasText(file.contentType()) ? file.contentType() : "application/octet-stream";

        if (!prefersUrl) {
            try {
                ArtifactDownloadDTO dl = artifactService.openPublicSignedDownload(file.artifactId());
                if (dl != null) {
                    if (StringUtils.hasText(dl.contentType())) {
                        contentType = dl.contentType();
                    }
                    if (dl.stream() != null) {
                        try (InputStream in = dl.stream()) {
                            fileBytes = in.readAllBytes();
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("读取工作区文件字节流失败（降级仅发签名链接）：artifactId={}, error={}",
                        file.artifactId(), e.getMessage());
                return;
            }
        }

        if (!prefersUrl && (fileBytes == null || fileBytes.length == 0)) {
            return;
        }
        try {
            adapter.sendFileReply(ChannelFileReplyParam.builder()
                    .reply(ChannelOutboundReplyDTO.fromInbound(ctx.getInbound(), ""))
                    .filename(filename)
                    .fileBytes(fileBytes)
                    .publicSignedUrl(signedUrl)
                    .contentType(contentType)
                    .build());
        } catch (Exception e) {
            log.warn("IM 渠道直传工作区文件失败（已附带签名下载直链）：channel={}, artifactId={}, filename={}, error={}",
                    ctx.getInbound().getChannelType().getCode(), file.artifactId(), filename, e.getMessage());
        }
    }

    private static String toAbsolutePublicUrl(String baseUrl, String pathOrUrl) {
        if (!StringUtils.hasText(pathOrUrl)) {
            return baseUrl;
        }
        String trimmed = pathOrUrl.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        return baseUrl + (trimmed.startsWith("/") ? trimmed : "/" + trimmed);
    }

    private static String extractCompactSnippet(String rawText, int maxLen) {
        if (!StringUtils.hasText(rawText)) {
            return "";
        }
        String singleLine = rawText.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (singleLine.length() <= maxLen) {
            return singleLine;
        }
        return singleLine.substring(0, Math.max(1, maxLen - 1)) + "…";
    }
}
