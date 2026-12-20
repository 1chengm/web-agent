package com.mcc.webagent.strategy.channel.delivery;

import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.channel.util.ChannelReplyTemplates;
import com.mcc.webagent.channel.util.PptOutlineFormatter;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.util.ArtifactDownloadSignUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.service.ArtifactService;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.InputStream;

/**
 * PPT 模式（{@code PPT}）IM 终态交付策略：
 * 负责大纲格式化下发、HMAC 无状态签名链接生成、按渠道偏好直传 {@code .pptx}（统一复用 {@link PptDeckManager#buildPptxFilename}）
 * 以及 {@code OUTLINE_READY} / {@code PPT_READY} 里程碑事件回填。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PptDeliveryStrategy implements ChannelDeliveryStrategy {

    private final WebAgentProperties properties;
    private final JwtUtils jwtUtils;
    private final PptDeckManager pptDeckManager;
    private final ArtifactService artifactService;
    private final ChannelTaskManager channelTaskManager;
    private final ChannelAdapterExecutor adapterExecutor;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.PPT;
    }

    @Override
    public void deliver(ChannelDeliveryContext ctx) {
        TurnCompletionResult result = ctx.getResult();
        String stage = result.pptStageInTurn() != null ? result.pptStageInTurn().trim() : "";
        if ("outline".equalsIgnoreCase(stage)) {
            deliverOutline(ctx);
            return;
        }
        if ("ready".equalsIgnoreCase(stage) && result.pptArtifactIdInTurn() != null) {
            deliverReadyFile(ctx, result.conversationId(), result.pptArtifactIdInTurn());
            return;
        }
        String text = StringUtils.hasText(result.assistantText()) ? result.assistantText() : "处理完成。";
        adapterExecutor.replyText(ctx.getInbound(), text);
    }

    private void deliverOutline(ChannelDeliveryContext ctx) {
        TurnCompletionResult result = ctx.getResult();
        ChannelTaskPO task = ctx.getTask();
        PptDeckPO deck = pptDeckManager.findByConversationId(result.conversationId());
        String seqPrefix = (task != null && task.getTaskSeq() != null)
                ? ("【任务 #" + task.getTaskSeq() + "】\n")
                : "";
        if (deck != null && deck.getOutlineJson() != null) {
            adapterExecutor.replyText(ctx.getInbound(), seqPrefix + PptOutlineFormatter.formatForIm(deck));
        } else {
            String fallback = StringUtils.hasText(result.assistantText())
                    ? result.assistantText()
                    : "PPT 大纲已生成，请回复「确认」开始生成完整演示文稿。";
            adapterExecutor.replyText(ctx.getInbound(), seqPrefix + fallback);
        }

        String deckTitle = resolveDeckTitle(deck, task);
        int slideCount = (deck != null && deck.getOutlineJson() != null && deck.getOutlineJson().getSlides() != null)
                ? deck.getOutlineJson().getSlides().size()
                : 0;
        String summary = slideCount > 0
                ? ("《" + deckTitle + "》大纲已生成（共 " + slideCount + " 页），待确认")
                : ("《" + deckTitle + "》大纲已生成，待确认");
        channelTaskManager.recordMilestone(task, ChannelTaskUpdateParam.builder()
                .conversationId(result.conversationId())
                .status(ChannelTaskStatusEnum.OUTLINE_DRAFT.getCode())
                .title(deckTitle)
                .latestSummary(summary)
                .eventType(ChannelTaskEventTypeEnum.OUTLINE_READY)
                .build());
    }

    private void deliverReadyFile(ChannelDeliveryContext ctx, Long conversationId, Long artifactId) {
        ChannelTaskPO task = ctx.getTask();
        ChannelAdapterStrategy adapter = adapterExecutor.findStrategy(ctx.getInbound().getChannelType()).orElse(null);
        String publicBaseUrl = properties.getChannel().resolvePublicBaseUrl();
        String secret = ArtifactDownloadSignUtils.resolveEffectiveSecret(
                properties.getChannel().getDownloadSignSecret(),
                jwtUtils.getEffectiveSecretRaw());
        PptDeckPO deck = conversationId != null ? pptDeckManager.findByConversationId(conversationId) : null;
        String deckTitle = resolveDeckTitle(deck, task);
        String displayFilename = PptDeckManager.buildPptxFilename(deckTitle);
        String signedUrl = ArtifactDownloadSignUtils.buildPublicDownloadUrl(
                publicBaseUrl,
                artifactId,
                displayFilename,
                properties.getChannel().getDownloadSignTtlSeconds(),
                secret);

        boolean adapterPrefersPublicUrl = adapter != null && adapter.prefersPublicFileUrl(signedUrl);
        byte[] fileBytes = null;
        String contentType = PptDeckManager.PPTX_CONTENT_TYPE;

        if (!adapterPrefersPublicUrl) {
            try {
                ArtifactDownloadDTO download = artifactService.openPublicSignedDownload(artifactId);
                if (download != null) {
                    if (StringUtils.hasText(download.filename())) {
                        displayFilename = download.filename().trim();
                    }
                    if (StringUtils.hasText(download.contentType())) {
                        contentType = download.contentType().trim();
                    }
                    if (download.stream() != null) {
                        try (InputStream in = download.stream()) {
                            fileBytes = in.readAllBytes();
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("读取 PPT 产物字节流失败（将仅下发 HMAC 签名直链），artifactId={}, error={}",
                        artifactId, e.getMessage());
            }
        }

        if (adapter != null && (adapterPrefersPublicUrl || (fileBytes != null && fileBytes.length > 0))) {
            try {
                adapter.sendFileReply(ChannelFileReplyParam.builder()
                        .reply(ChannelOutboundReplyDTO.fromInbound(ctx.getInbound(), ""))
                        .filename(displayFilename)
                        .fileBytes(fileBytes)
                        .publicSignedUrl(signedUrl)
                        .contentType(contentType)
                        .build());
                log.info("通过 IM 渠道直传 .pptx 成功：channel={}, artifactId={}, filename={}, preferUrl={}",
                        ctx.getInbound().getChannelType().getCode(), artifactId, displayFilename, adapterPrefersPublicUrl);
            } catch (Exception e) {
                log.warn("通过 IM 渠道直传 .pptx 失败（将降级附带签名下载直链），channel={}, artifactId={}, error={}",
                        ctx.getInbound().getChannelType().getCode(), artifactId, e.getMessage());
            }
        }

        StringBuilder summaryBuf = new StringBuilder(256);
        if (task != null && task.getTaskSeq() != null) {
            summaryBuf.append("【任务 #").append(task.getTaskSeq()).append("】");
        }
        summaryBuf.append("《").append(deckTitle).append("》PPT 已生成！\n下载链接：").append(signedUrl);
        if (!ctx.isGroup() && conversationId != null) {
            summaryBuf.append("\n工作台在线精修：").append(publicBaseUrl).append("/c/").append(conversationId);
        }
        adapterExecutor.replyText(ctx.getInbound(), summaryBuf.toString());

        String taskSummary = buildReadyPptSummary(deckTitle, deck);
        channelTaskManager.recordMilestone(task, ChannelTaskUpdateParam.builder()
                .conversationId(conversationId)
                .status(ChannelTaskStatusEnum.READY.getCode())
                .title(deckTitle)
                .latestSummary(taskSummary)
                .publicUrl(signedUrl)
                .eventType(ChannelTaskEventTypeEnum.PPT_READY)
                .build());
        log.info("IM PPT 成品交付完成：channel={}, convId={}, taskSeq={}, artifactId={}",
                ctx.getInbound().getChannelType().getCode(), conversationId,
                task != null ? task.getTaskSeq() : null, artifactId);
    }

    /**
     * 统计 PPT 中所有配图块的已生成数量与总数（{@code [readyCount, totalImageBlocks]}）。
     */
    public static int[] countDeckImageStats(PptDeckPO deck) {
        if (deck == null || deck.getSlidesJson() == null || deck.getSlidesJson().isEmpty()) {
            return new int[]{0, 0};
        }
        int ready = 0;
        int total = 0;
        for (PptSlideDTO slide : deck.getSlidesJson()) {
            if (slide == null || slide.getBlocks() == null) {
                continue;
            }
            for (PptBlockDTO block : slide.getBlocks()) {
                if (block != null && "image".equalsIgnoreCase(block.getType())) {
                    total++;
                    if (StringUtils.hasText(block.getImageUrl())) {
                        ready++;
                    }
                }
            }
        }
        return new int[]{ready, total};
    }

    private static String buildReadyPptSummary(String deckTitle, PptDeckPO deck) {
        int slideCount = (deck != null && deck.getSlidesJson() != null) ? deck.getSlidesJson().size() : 0;
        Integer rev = deck != null ? deck.getRevision() : null;
        int[] imgStats = countDeckImageStats(deck);
        StringBuilder sb = new StringBuilder(96);
        sb.append("《").append(deckTitle).append("》");
        if (rev != null && rev > 0) {
            sb.append("v").append(rev).append(' ');
        }
        sb.append("已导出 .pptx");
        if (slideCount > 0 || imgStats[1] > 0) {
            sb.append("（");
            if (slideCount > 0) {
                sb.append("共 ").append(slideCount).append(" 页");
            }
            if (imgStats[1] > 0) {
                if (slideCount > 0) {
                    sb.append("，");
                }
                if (imgStats[0] < imgStats[1]) {
                    sb.append("配图 ").append(imgStats[0]).append('/').append(imgStats[1]).append(" 成功，部分降级占位");
                } else {
                    sb.append("配图 ").append(imgStats[0]).append('/').append(imgStats[1]).append(" 完整");
                }
            }
            sb.append("）");
        }
        return sb.toString();
    }

    private static String resolveDeckTitle(PptDeckPO deck, ChannelTaskPO task) {
        if (deck != null) {
            PptOutlineDTO outline = deck.getOutlineJson();
            if (outline != null && StringUtils.hasText(outline.getTitle())) {
                return outline.getTitle().trim();
            }
            if (StringUtils.hasText(deck.getTitle())) {
                return deck.getTitle().trim();
            }
        }
        return ChannelReplyTemplates.resolveTaskDisplayTitle(task, null, "演示文稿");
    }
}
