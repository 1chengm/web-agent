package com.mcc.webagent.agent.tool;

import com.mcc.webagent.channel.util.ChannelContextFormatter;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.vo.WorkspaceFileArtifactVO;
import com.mcc.webagent.service.SiteService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * IM 主干 {@code chat} Agent 专属 L2 只读任务观测工具（{@code inspect_channel_task}）：
 * <ul>
 *   <li>严格绑定当前 {@link RuntimeContext} 中的 {@link ChannelTaskWindowParam}，物理杜绝跨用户/跨群越权查询；</li>
 *   <li>按需返回指定任务 {@code #taskSeq} 的最新状态、控制面事件轨迹、PPT 页面与配图完成度（或 WebApp 版本状态）及分支近 4 条对话摘要；</li>
 *   <li>纯只读、零副作用，替代主干盲目调用 {@code memory_search} / {@code session_search}。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChannelTaskInspectTool implements AgentTool {

    public static final String TOOL_NAME = "inspect_channel_task";

    private static final int MAX_TASK_EVENTS = 6;
    private static final int MAX_BRANCH_MESSAGES = 4;
    private static final int MAX_BRANCH_DIALOGUE_CHARS = 900;
    private static final int MAX_EVENT_TEXT_CHARS = 800;

    private final ChannelTaskManager channelTaskManager;
    private final PptDeckManager pptDeckManager;
    private final SiteService siteService;
    private final TurnPersistenceManager turnPersistenceManager;
    private final ArtifactManager artifactManager;

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return "只读查看当前 IM 聊天窗口内指定编号（#taskSeq）的 PPT 或 Task 任务实时详情，包括最新阶段、控制面活动轨迹、PPT 各页/配图完成情况、网页版本状态、已交付工作区文件清单以及分支最近修改记录。";
    }

    @Override
    public Map<String, Object> getParameters() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "taskSeq", Map.of(
                                "type", "integer",
                                "description", "当前聊天窗口中的任务短编号（例如 1、2、3，对应 #1、#2、#3）")),
                "required", List.of("taskSeq"));
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> inspectSync(param))
                .subscribeOn(Schedulers.boundedElastic());
    }

    ToolResultBlock inspectSync(ToolCallParam param) {
        RuntimeContext rc = param != null ? param.getRuntimeContext() : null;
        ChannelTaskWindowParam window = rc != null ? rc.get(ChannelTaskWindowParam.class) : null;
        if (window == null) {
            return ToolResultBlock.error("当前会话不在 IM 窗口上下文中，无法查询窗口任务详情。");
        }

        Map<String, Object> input = param.getInput() != null ? param.getInput() : Collections.emptyMap();
        Integer taskSeq = parseTaskSeq(input.get("taskSeq"));
        if (taskSeq == null || taskSeq <= 0) {
            return ToolResultBlock.error("taskSeq 参数必须是大于 0 的整数任务编号。");
        }

        ChannelTaskPO task = channelTaskManager.findByWindowAndSeq(window, taskSeq);
        if (task == null) {
            return ToolResultBlock.error("当前聊天窗口未找到未归档的任务 #" + taskSeq + "。");
        }

        Map<String, Object> snapshot = new LinkedHashMap<>(12);
        snapshot.put("taskSeq", task.getTaskSeq());
        snapshot.put("mode", task.getMode());
        snapshot.put("title", task.getTitle());
        snapshot.put("status", task.getStatus());
        snapshot.put("latestSummary", task.getLatestSummary());
        if (StringUtils.hasText(task.getPublicUrl())) {
            snapshot.put("publicUrl", task.getPublicUrl());
        }
        if (task.getUpdatedAt() != null) {
            snapshot.put("updatedAt", task.getUpdatedAt().toString());
        }

        List<ChannelTaskEventPO> events = channelTaskManager.listRecentTaskEvents(task.getId(), MAX_TASK_EVENTS);
        String eventTimeline = ChannelContextFormatter.formatRecentActivityForRouter(events, MAX_EVENT_TEXT_CHARS);
        if (!eventTimeline.isEmpty()) {
            snapshot.put("recentEvents", eventTimeline);
        }

        Long branchConvId = task.getConversationId();
        if (branchConvId != null && branchConvId > 0L) {
            if (AgentModeEnum.PPT.matches(task.getMode())) {
                Map<String, Object> pptDetail = buildPptDetail(branchConvId);
                if (!pptDetail.isEmpty()) {
                    snapshot.put("pptDetail", pptDetail);
                }
            } else if (AgentModeEnum.TASK.matches(task.getMode())) {
                Map<String, Object> webDetail = buildWebAppDetail(branchConvId);
                if (!webDetail.isEmpty()) {
                    snapshot.put("webAppDetail", webDetail);
                }
                List<Map<String, Object>> files = buildWorkspaceFilesDetail(branchConvId);
                if (!files.isEmpty()) {
                    snapshot.put("workspaceFiles", files);
                }
            }

            List<ChatMessagePO> branchMsgs = turnPersistenceManager.listRecentMessages(branchConvId, MAX_BRANCH_MESSAGES);
            String dialogue = ChannelContextFormatter.formatRecentTrunkMessagesForRouter(branchMsgs, MAX_BRANCH_DIALOGUE_CHARS);
            if (!dialogue.isEmpty()) {
                snapshot.put("recentBranchMessages", dialogue);
            }
        }

        try {
            return ToolResultBlock.text(JsonUtils.toJson(snapshot));
        } catch (Exception e) {
            log.warn("序列化 inspect_channel_task 结果失败：taskSeq={}, err={}", taskSeq, e.getMessage());
            return ToolResultBlock.text("任务 #" + task.getTaskSeq() + "（" + task.getStatus() + "）：" + task.getLatestSummary());
        }
    }

    private Map<String, Object> buildPptDetail(Long branchConvId) {
        PptDeckPO deck = pptDeckManager.findByConversationId(branchConvId);
        if (deck == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> detail = new LinkedHashMap<>(12);
        detail.put("title", deck.getTitle());
        detail.put("themeId", deck.getThemeId());
        detail.put("deckStatus", deck.getStatus());
        detail.put("stage", deck.getStage());
        detail.put("revision", deck.getRevision());
        if (StringUtils.hasText(deck.getErrorMsg())) {
            detail.put("errorMsg", deck.getErrorMsg());
        }

        List<PptSlideDTO> slides = deck.getSlidesJson();
        if (slides != null && !slides.isEmpty()) {
            int readyCount = 0;
            List<Integer> fallbackPages = new ArrayList<>();
            int imageTotal = 0;
            int imageReady = 0;
            Set<Integer> missingImagePages = new LinkedHashSet<>();
            List<String> slideTitles = new ArrayList<>(slides.size());

            for (PptSlideDTO slide : slides) {
                if (slide == null) {
                    continue;
                }
                if (PptSlideStatusEnum.READY.matches(slide.getStatus())) {
                    readyCount++;
                } else if (PptSlideStatusEnum.FALLBACK.matches(slide.getStatus())) {
                    fallbackPages.add(slide.getPageIndex());
                }
                slideTitles.add("P" + slide.getPageIndex() + ":" + (slide.getTitle() != null ? slide.getTitle() : ""));
                if (slide.getBlocks() != null) {
                    for (PptBlockDTO block : slide.getBlocks()) {
                        if (block != null && "image".equalsIgnoreCase(block.getType())) {
                            imageTotal++;
                            if (StringUtils.hasText(block.getImageUrl())) {
                                imageReady++;
                            } else {
                                missingImagePages.add(slide.getPageIndex());
                            }
                        }
                    }
                }
            }
            detail.put("slideCount", slides.size());
            detail.put("readySlideCount", readyCount);
            if (!fallbackPages.isEmpty()) {
                detail.put("fallbackPages", fallbackPages);
            }
            detail.put("imageTotal", imageTotal);
            detail.put("imageReady", imageReady);
            if (!missingImagePages.isEmpty()) {
                detail.put("missingImagePages", new ArrayList<>(missingImagePages));
            }
            detail.put("slideTitles", slideTitles);
        } else if (deck.getOutlineJson() != null && deck.getOutlineJson().getSlides() != null) {
            List<PptOutlineDTO.SlideOutlineItem> outlineSlides = deck.getOutlineJson().getSlides();
            detail.put("outlineSlideCount", outlineSlides.size());
            List<String> titles = new ArrayList<>(outlineSlides.size());
            for (PptOutlineDTO.SlideOutlineItem item : outlineSlides) {
                if (item != null) {
                    titles.add("P" + item.getPageIndex() + ":" + (item.getTitle() != null ? item.getTitle() : ""));
                }
            }
            detail.put("outlineTitles", titles);
        }
        return detail;
    }

    private Map<String, Object> buildWebAppDetail(Long branchConvId) {
        SiteDTO site = siteService.findByConversationId(branchConvId);
        if (site == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> detail = new LinkedHashMap<>(6);
        detail.put("siteId", site.getId());
        detail.put("title", site.getTitle());
        detail.put("status", site.getStatus());
        detail.put("previewVersion", site.getPreviewVersion());
        detail.put("currentVersion", site.getCurrentVersion());
        return detail;
    }

    private List<Map<String, Object>> buildWorkspaceFilesDetail(Long branchConvId) {
        List<WorkspaceFileArtifactVO> files = artifactManager.listWorkspaceFilesByConversationId(branchConvId);
        if (files.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> list = new ArrayList<>(files.size());
        for (WorkspaceFileArtifactVO file : files) {
            Map<String, Object> item = new LinkedHashMap<>(6);
            item.put("artifactId", file.getArtifactId());
            item.put("filename", file.getFilename());
            if (StringUtils.hasText(file.getTitle())) {
                item.put("title", file.getTitle());
            }
            if (file.getSizeBytes() != null) {
                item.put("sizeBytes", file.getSizeBytes());
            }
            if (StringUtils.hasText(file.getPreviewMode())) {
                item.put("previewMode", file.getPreviewMode());
            }
            list.add(item);
        }
        return list;
    }

    private static Integer parseTaskSeq(Object val) {
        if (val instanceof Number n) {
            return n.intValue();
        }
        if (val instanceof String s && !s.isBlank()) {
            String cleaned = s.trim().replaceFirst("^[#＃]", "");
            try {
                return Integer.parseInt(cleaned);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
