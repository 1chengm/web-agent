package com.mcc.webagent.manager;

import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ExpiringCache;
import com.mcc.webagent.model.dto.ChannelInboundAttachmentDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.param.ChannelAttachmentDownloadParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.vo.ArtifactUploadVO;
import com.mcc.webagent.service.ArtifactService;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IM 渠道入站附件存储与缓存管理器（纯 Manager 层）：
 * 仅负责附件下载落库、消息引用索引缓存（30 分钟）与待指令文档暂存收件箱（10 分钟）读写，
 * 不耦合斜杠指令解析或轮次编排流控。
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
    private final ChannelAdapterExecutor adapterExecutor;

    private final ExpiringCache<List<ArtifactUploadVO>> pendingAttachmentsCache = new ExpiringCache<>(CACHE_MAX_CAP);
    private final ExpiringCache<List<ArtifactUploadVO>> messageAttachmentsCache = new ExpiringCache<>(CACHE_MAX_CAP);

    /**
     * 判断入站消息是否携带直接附件或命中了本地已缓存的引用附件（供未绑定群友快速拦截，避免触发远端拉取）。
     */
    public boolean hasDirectOrCachedQuoted(ChannelInboundMessageDTO inbound, ChannelTaskWindowParam window) {
        return !CollectionUtils.isEmpty(inbound.getAttachments())
                || !lookupQuoted(window, inbound.getQuotedMessageRefKey()).isEmpty();
    }

    /**
     * 下载并归档本条消息直带附件与被引用父消息附件，建立引用索引缓存并返回去重后的附件列表。
     */
    public List<ArtifactUploadVO> ingestInboundAttachments(
            ChannelInboundMessageDTO inbound, ChannelTaskWindowParam window, Long ownerUserId) {
        ChannelAdapterStrategy adapter = adapterExecutor.findStrategy(inbound.getChannelType()).orElse(null);
        List<ChannelInboundAttachmentDTO> directRaw = !CollectionUtils.isEmpty(inbound.getAttachments())
                ? inbound.getAttachments() : List.of();
        String quotedRef = inbound.getQuotedMessageRefKey();
        List<ArtifactUploadVO> quotedCached = lookupQuoted(window, quotedRef);
        List<ChannelInboundAttachmentDTO> quotedRaw = (adapter != null && quotedCached.isEmpty() && StringUtils.hasText(quotedRef))
                ? adapter.fetchQuotedAttachments(quotedRef) : List.of();

        List<ChannelInboundAttachmentDTO> rawToIngest = new ArrayList<>(directRaw.size() + quotedRaw.size());
        rawToIngest.addAll(directRaw);
        rawToIngest.addAll(quotedRaw);
        List<ArtifactUploadVO> ingested = downloadAndUpload(adapter, inbound, ownerUserId, rawToIngest);
        if (!ingested.isEmpty() && StringUtils.hasText(inbound.getMessageRefKey())) {
            messageAttachmentsCache.put(cacheKey(window, inbound.getMessageRefKey()), ingested, MESSAGE_REF_TTL_MS);
        }
        return mergeAttachments(quotedCached, ingested);
    }

    /**
     * 将纯文档附件追加暂存至收件箱（10 分钟 TTL），返回累计暂存列表。
     */
    public List<ArtifactUploadVO> stagePending(
            ChannelTaskWindowParam window, String externalUserId, List<ArtifactUploadVO> current) {
        String pendingKey = cacheKey(window, externalUserId);
        List<ArtifactUploadVO> accumulated = mergeAttachments(pendingAttachmentsCache.get(pendingKey), current);
        pendingAttachmentsCache.put(pendingKey, accumulated, PENDING_TTL_MS);
        return accumulated;
    }

    /**
     * 只读查看该用户在当前窗口下的暂存附件，并与本轮附件合并（不消费缓存，避免查询类指令误清暂存）。
     */
    public List<ArtifactUploadVO> peekMergedPending(
            ChannelTaskWindowParam window, String externalUserId, List<ArtifactUploadVO> current) {
        List<ArtifactUploadVO> pending = pendingAttachmentsCache.get(cacheKey(window, externalUserId));
        return mergeAttachments(pending, current);
    }

    /**
     * 消费/清空指定窗口下该用户的暂存文档（真正提交 Agent 轮次或执行 {@code /new} 时调用）。
     */
    public void clearPending(ChannelTaskWindowParam window, String externalUserId) {
        pendingAttachmentsCache.remove(cacheKey(window, externalUserId));
    }

    private List<ArtifactUploadVO> downloadAndUpload(
            ChannelAdapterStrategy adapter,
            ChannelInboundMessageDTO inbound,
            Long ownerUserId,
            List<ChannelInboundAttachmentDTO> attachments) {
        if (adapter == null || attachments.isEmpty()) {
            return List.of();
        }
        List<ArtifactUploadVO> ingested = new ArrayList<>(attachments.size());
        long maxBytes = FileSceneEnum.ATTACHMENT.getMaxSizeBytes();
        for (ChannelInboundAttachmentDTO att : attachments) {
            try {
                byte[] bytes = adapter.downloadInboundAttachment(ChannelAttachmentDownloadParam.builder()
                        .attachment(att)
                        .maxBytes(maxBytes)
                        .build());
                ingested.add(artifactService.uploadAttachmentBytes(
                        ownerUserId, null, att.getFilename(), att.getContentType(), bytes));
            } catch (BusinessException be) {
                log.warn("IM 附件入库被拒绝：filename={}, error={}", att.getFilename(), be.getMessage());
                adapterExecutor.replyText(inbound, "附件「" + att.getFilename() + "」暂无法处理：" + be.getMessage());
            } catch (Exception e) {
                log.warn("下载或归档 IM 附件异常：filename={}, error={}", att.getFilename(), e.getMessage());
                adapterExecutor.replyText(inbound, "附件「" + att.getFilename() + "」下载失败，请稍后重试。");
            }
        }
        return List.copyOf(ingested);
    }

    private List<ArtifactUploadVO> lookupQuoted(ChannelTaskWindowParam window, String quotedRef) {
        if (!StringUtils.hasText(quotedRef)) {
            return List.of();
        }
        List<ArtifactUploadVO> cached = messageAttachmentsCache.get(cacheKey(window, quotedRef));
        return cached != null ? cached : List.of();
    }

    private List<ArtifactUploadVO> mergeAttachments(List<ArtifactUploadVO> first, List<ArtifactUploadVO> second) {
        Map<Long, ArtifactUploadVO> byId = new LinkedHashMap<>();
        if (first != null) {
            for (ArtifactUploadVO item : first) {
                if (byId.size() < MAX_STAGED_ATTACHMENTS) {
                    byId.putIfAbsent(item.getArtifactId(), item);
                }
            }
        }
        if (second != null) {
            for (ArtifactUploadVO item : second) {
                if (byId.size() < MAX_STAGED_ATTACHMENTS) {
                    byId.putIfAbsent(item.getArtifactId(), item);
                }
            }
        }
        return List.copyOf(byId.values());
    }

    private String cacheKey(ChannelTaskWindowParam window, String suffix) {
        return window.getChannelType() + ":" + window.getAppId() + ":"
                + window.getExternalChatId() + ":" + suffix.trim();
    }
}
