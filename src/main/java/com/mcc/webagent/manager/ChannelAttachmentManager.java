package com.mcc.webagent.manager;

import com.mcc.webagent.channel.util.ChannelReplyTemplates;
import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArtifactFileUtils;
import com.mcc.webagent.common.util.ExpiringCache;
import com.mcc.webagent.model.dto.ChannelInboundAttachmentDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.param.ChannelAttachmentDownloadParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.vo.ArtifactUploadVO;
import com.mcc.webagent.service.ArtifactService;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * IM 渠道入站附件生命周期管理器（Manager 层）：
 * 统一托管附件下载落库、消息引用附件索引缓存（30 分钟）与纯文档待指令暂存收件箱（10 分钟），
 * 从 {@code ChannelIngressServiceImpl} 彻底解耦附件缓存与 {@link ArtifactService} 依赖。
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ChannelAttachmentManager {

    private static final int CACHE_MAX_CAP = 2_000;
    private static final long PENDING_TTL_MS = Duration.ofMinutes(10).toMillis();
    private static final long MESSAGE_REF_TTL_MS = Duration.ofMinutes(30).toMillis();
    private static final int MAX_STAGED_ATTACHMENTS = 10;

    private final ArtifactService artifactService;

    private final ExpiringCache<List<StagedAttachment>> pendingAttachmentsCache = new ExpiringCache<>(CACHE_MAX_CAP);
    private final ExpiringCache<List<StagedAttachment>> messageAttachmentsCache = new ExpiringCache<>(CACHE_MAX_CAP);

    private record StagedAttachment(Long artifactId, String filename) {
    }

    /**
     * 本轮 IM 附件准备结果：承载最终附件列表及是否在本阶段终结本轮。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TurnAttachmentResult {

        /** 是否已在本阶段终结本轮（如纯文档已暂存等待后续指令，或纯附件下载失败已回复错误）。 */
        private boolean stopTurn;

        @Builder.Default
        private List<Long> attachmentIds = List.of();

        @Builder.Default
        private List<String> attachmentFilenames = List.of();
    }

    /**
     * 判断入站消息是否携带直接附件或命中了本地已缓存的引用附件（供未绑定群友快速权限拦截，避免触发远端拉取）。
     */
    public boolean hasDirectOrCachedQuoted(ChannelInboundMessageDTO inbound, ChannelTaskWindowParam window) {
        return !CollectionUtils.isEmpty(inbound.getAttachments())
                || !lookupQuoted(window, inbound.getQuotedMessageRefKey()).isEmpty();
    }

    /**
     * 清理指定窗口下该用户的待指令暂存文档（如用户主动执行 {@code /new} 开启新话题）。
     */
    public void clearPending(ChannelTaskWindowParam window, String externalUserId) {
        pendingAttachmentsCache.remove(buildPendingKey(window, externalUserId));
    }

    /**
     * 准备本轮附件上下文：引用回查 → 下载入库 → 索引建表 → 纯文档暂存收件箱或文本指令合并消费。
     */
    public TurnAttachmentResult prepareTurnAttachments(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            ChannelTaskWindowParam window,
            Long ownerUserId,
            String rawText,
            Consumer<String> replyCallback) {
        List<ChannelInboundAttachmentDTO> directRaw = !CollectionUtils.isEmpty(inbound.getAttachments())
                ? inbound.getAttachments() : List.of();
        String quotedRef = inbound.getQuotedMessageRefKey();
        List<StagedAttachment> quotedCached = lookupQuoted(window, quotedRef);
        List<ChannelInboundAttachmentDTO> quotedRaw = (quotedCached.isEmpty() && StringUtils.hasText(quotedRef))
                ? adapter.fetchQuotedAttachments(quotedRef) : List.of();

        List<ChannelInboundAttachmentDTO> rawToIngest = new ArrayList<>(directRaw.size() + quotedRaw.size());
        rawToIngest.addAll(directRaw);
        rawToIngest.addAll(quotedRaw);
        List<StagedAttachment> ingested = ingestAttachments(adapter, ownerUserId, rawToIngest, replyCallback);
        if (!ingested.isEmpty() && StringUtils.hasText(inbound.getMessageRefKey())) {
            messageAttachmentsCache.put(
                    buildMessageRefKey(window, inbound.getMessageRefKey()), ingested, MESSAGE_REF_TTL_MS);
        }
        if (!rawToIngest.isEmpty() && ingested.isEmpty() && quotedCached.isEmpty() && !StringUtils.hasText(rawText)) {
            return TurnAttachmentResult.builder().stopTurn(true).build();
        }

        List<StagedAttachment> current = merge(quotedCached, ingested);
        boolean hasDocument = current.stream()
                .anyMatch(att -> !FileSceneEnum.isSafeInlineImageExtension(ArtifactFileUtils.extractExtension(att.filename())));
        if (!StringUtils.hasText(rawText) && hasDocument) {
            String pendingKey = buildPendingKey(window, inbound.getExternalUserId());
            List<StagedAttachment> accumulated = merge(pendingAttachmentsCache.get(pendingKey), current);
            pendingAttachmentsCache.put(pendingKey, accumulated, PENDING_TTL_MS);
            replyCallback.accept(ChannelReplyTemplates.stagedDocumentsAck(
                    accumulated.stream().map(StagedAttachment::filename).toList()));
            return TurnAttachmentResult.builder().stopTurn(true).build();
        }

        List<StagedAttachment> effective = (StringUtils.hasText(rawText) && !isUtilitySlashCommand(rawText))
                ? merge(pendingAttachmentsCache.remove(buildPendingKey(window, inbound.getExternalUserId())), current)
                : current;
        return TurnAttachmentResult.builder()
                .attachmentIds(effective.stream().map(StagedAttachment::artifactId).toList())
                .attachmentFilenames(effective.stream().map(StagedAttachment::filename).toList())
                .build();
    }

    private List<StagedAttachment> ingestAttachments(
            ChannelAdapterStrategy adapter,
            Long ownerUserId,
            List<ChannelInboundAttachmentDTO> attachments,
            Consumer<String> replyCallback) {
        if (attachments.isEmpty()) {
            return List.of();
        }
        List<StagedAttachment> ingested = new ArrayList<>(attachments.size());
        long maxBytes = FileSceneEnum.ATTACHMENT.getMaxSizeBytes();
        for (ChannelInboundAttachmentDTO att : attachments) {
            try {
                byte[] bytes = adapter.downloadInboundAttachment(ChannelAttachmentDownloadParam.builder()
                        .attachment(att)
                        .maxBytes(maxBytes)
                        .build());
                ArtifactUploadVO uploaded = artifactService.uploadAttachmentBytes(
                        ownerUserId, null, att.getFilename(), att.getContentType(), bytes);
                ingested.add(new StagedAttachment(uploaded.getArtifactId(), uploaded.getFilename()));
            } catch (BusinessException be) {
                log.warn("IM 附件入库被拒绝：filename={}, error={}", att.getFilename(), be.getMessage());
                replyCallback.accept("附件「" + att.getFilename() + "」暂无法处理：" + be.getMessage());
            } catch (Exception e) {
                log.warn("下载或归档 IM 附件异常：filename={}, error={}", att.getFilename(), e.getMessage());
                replyCallback.accept("附件「" + att.getFilename() + "」下载失败，请稍后重试。");
            }
        }
        return List.copyOf(ingested);
    }

    private List<StagedAttachment> lookupQuoted(ChannelTaskWindowParam window, String quotedRef) {
        if (!StringUtils.hasText(quotedRef)) {
            return List.of();
        }
        List<StagedAttachment> cached = messageAttachmentsCache.get(buildMessageRefKey(window, quotedRef));
        return cached != null ? cached : List.of();
    }

    @SafeVarargs
    private static List<StagedAttachment> merge(List<StagedAttachment>... groups) {
        Map<Long, StagedAttachment> byId = new LinkedHashMap<>();
        for (List<StagedAttachment> group : groups) {
            if (group == null) {
                continue;
            }
            for (StagedAttachment item : group) {
                if (byId.size() >= MAX_STAGED_ATTACHMENTS) {
                    break;
                }
                byId.putIfAbsent(item.artifactId(), item);
            }
        }
        return List.copyOf(byId.values());
    }

    private static boolean isUtilitySlashCommand(String rawText) {
        String lower = rawText.trim().toLowerCase(Locale.ROOT);
        return lower.equals("/new") || lower.equals("/help") || lower.equals("/tasks")
                || lower.startsWith("/bind");
    }

    private static String buildPendingKey(ChannelTaskWindowParam window, String externalUserId) {
        return window.getChannelType() + ":" + window.getAppId() + ":"
                + window.getExternalChatId() + ":" + externalUserId;
    }

    private static String buildMessageRefKey(ChannelTaskWindowParam window, String refKey) {
        return window.getChannelType() + ":" + window.getAppId() + ":"
                + window.getExternalChatId() + ":" + refKey.trim();
    }
}
