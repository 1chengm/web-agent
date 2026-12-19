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
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.service.ArtifactService;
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
 *   <li>Vue 网页应用预览版（{@code builtSiteVersionInTurn != null}）：按 DM/群聊安全边界下发预览提示 + {@code /publish} 指引，记录 {@code PREVIEW_READY}；</li>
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
    private final ChannelTaskManager channelTaskManager;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.TASK;
    }

    @Override
    public void deliver(ChannelDeliveryContext ctx) {
        TurnCompletionResult result = ctx.result();
        ChannelTaskPO task = ctx.task();
        boolean hasWebApp = result.builtSiteVersionInTurn() != null;
        List<TurnCompletionResult.PublishedWorkspaceFile> files = result.publishedWorkspaceFilesInTurn();
        boolean hasFiles = files != null && !files.isEmpty();

        String baseText = StringUtils.hasText(result.assistantText())
                ? result.assistantText()
                : (hasWebApp ? "网页应用预览版已构建完成。" : (hasFiles ? "任务文件已生成。" : "任务已处理完成。"));

        if (!hasWebApp && !hasFiles) {
            ctx.replyText(baseText);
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
            if (!ctx.group() && result.conversationId() != null) {
                replyBuf.append("\n工作台在线预览：").append(publicBaseUrl).append("/c/").append(result.conversationId());
            }
        }

        if (hasWebApp) {
            int ver = result.builtSiteVersionInTurn();
            String publishHint = (task != null && task.getTaskSeq() != null)
                    ? ("/publish #" + task.getTaskSeq() + "（或直接回复 /publish）")
                    : "/publish";
            if (ctx.group()) {
                replyBuf.append("\n\n").append(seqTag).append("网页应用预览版本 v").append(ver)
                        .append(" 已就绪（尚未发布）。\n已绑定成员回复 ").append(publishHint)
                        .append(" 即可一键发布获取全群免登访问链接！");
            } else {
                String workbenchUrl = publicBaseUrl + "/c/" + result.conversationId();
                replyBuf.append("\n\n").append(seqTag).append("网页应用预览版本 v").append(ver)
                        .append(" 已就绪（尚未发布）。\n直接回复 ").append(publishHint)
                        .append(" 即可一键发布获取免登公开链接；\n工作台预览与编辑：").append(workbenchUrl);
            }
        }

        ctx.replyText(replyBuf.toString());

        String briefHighlight = extractCompactSnippet(baseText, 64);
        if (hasFiles) {
            String fileSummary = "已交付 " + files.size() + " 个工作区文件（"
                    + files.stream().map(f -> StringUtils.hasText(f.filename()) ? f.filename() : String.valueOf(f.artifactId()))
                    .limit(3).reduce((a, b) -> a + "、" + b).orElse("")
                    + "）";
            ChannelTaskStatusEnum nextStatus = hasWebApp ? ChannelTaskStatusEnum.PREVIEW : ChannelTaskStatusEnum.READY;
            channelTaskManager.recordMilestone(task, ChannelTaskUpdateParam.builder()
                    .conversationId(result.conversationId())
                    .status(nextStatus.getCode())
                    .latestSummary(fileSummary)
                    .publicUrl(firstSignedUrl)
                    .eventType(ChannelTaskEventTypeEnum.FILES_READY)
                    .build());
        }
        if (hasWebApp) {
            int ver = result.builtSiteVersionInTurn();
            String summary = StringUtils.hasText(briefHighlight)
                    ? ("预览版 v" + ver + " 已就绪（尚未发布）：" + briefHighlight)
                    : ("预览版 v" + ver + " 已就绪（尚未发布）");
            channelTaskManager.recordMilestone(task, ChannelTaskUpdateParam.builder()
                    .conversationId(result.conversationId())
                    .status(ChannelTaskStatusEnum.PREVIEW.getCode())
                    .latestSummary(summary)
                    .eventType(ChannelTaskEventTypeEnum.PREVIEW_READY)
                    .build());
        }

        log.info("IM Task 多产物交付完成：channel={}, convId={}, taskSeq={}, webVersion={}, fileCount={}",
                ctx.inbound().getChannelType().getCode(), result.conversationId(),
                task != null ? task.getTaskSeq() : null,
                result.builtSiteVersionInTurn(),
                files != null ? files.size() : 0);
    }

    private void sendFileBestEffort(
            ChannelDeliveryContext ctx,
            TurnCompletionResult.PublishedWorkspaceFile file,
            String filename,
            String signedUrl) {
        boolean prefersUrl = ctx.adapter().prefersPublicFileUrl(signedUrl);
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
            ctx.adapter().sendFileReply(ChannelFileReplyParam.builder()
                    .reply(ChannelOutboundReplyDTO.fromInbound(ctx.inbound(), ""))
                    .filename(filename)
                    .fileBytes(fileBytes)
                    .publicSignedUrl(signedUrl)
                    .contentType(contentType)
                    .build());
        } catch (Exception e) {
            log.warn("IM 渠道直传工作区文件失败（已附带签名下载直链）：channel={}, artifactId={}, filename={}, error={}",
                    ctx.inbound().getChannelType().getCode(), file.artifactId(), filename, e.getMessage());
        }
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
