package com.mcc.webagent.agent.tool;

import com.mcc.webagent.agent.context.PptRunContext;
import com.mcc.webagent.agent.context.TurnPptContext;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.param.PptAgentThemeSwitchParam;
import com.mcc.webagent.model.param.PptDeckGenerateParam;
import com.mcc.webagent.model.param.PptOutlineGenerateParam;
import com.mcc.webagent.model.param.PptSlideRewriteParam;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.service.PptWorkflowService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PPT 模式受控领域工具工厂：直接构造 4 个实现官方 {@link AgentTool} 接口的标准工具实例
 * （{@code generate_ppt_outline} / {@code generate_ppt_deck} / {@code edit_ppt_slide} / {@code switch_ppt_theme}），
 * 与 {@code BuildAndPreviewSiteTool} 模式完全一致，零反射注解扫描。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
@RequiredArgsConstructor
public class PptAgentToolFactory {

    public static final String TOOL_GENERATE_OUTLINE = "generate_ppt_outline";
    public static final String TOOL_GENERATE_DECK = "generate_ppt_deck";
    public static final String TOOL_EDIT_SLIDE = "edit_ppt_slide";
    public static final String TOOL_SWITCH_THEME = "switch_ppt_theme";

    private final PptWorkflowService pptWorkflowService;

    /**
     * 创建注册到 {@code PptModeHandler} 的 4 个标准 {@link AgentTool} 实例。
     */
    public List<AgentTool> createTools() {
        return List.of(
                new GeneratePptOutlineTool(),
                new GeneratePptDeckTool(),
                new EditPptSlideTool(),
                new SwitchPptThemeTool());
    }

    private String toCompactResultJson(PptDeckVO vo, String action) {
        try {
            Map<String, Object> summary = new LinkedHashMap<>(12);
            summary.put("action", action);
            summary.put("deckId", vo.getId());
            summary.put("artifactId", vo.getArtifactId());
            summary.put("title", vo.getTitle());
            summary.put("themeId", vo.getThemeId());
            summary.put("status", vo.getStatus());
            summary.put("stage", vo.getStage());
            summary.put("revision", vo.getRevision());
            summary.put("outlineSlides", vo.getOutline() != null && vo.getOutline().getSlides() != null
                    ? vo.getOutline().getSlides().size()
                    : 0);
            summary.put("generatedSlides", vo.getSlides() != null ? vo.getSlides().size() : 0);
            summary.put("downloadUrl", vo.getDownloadUrl());
            if (TOOL_GENERATE_OUTLINE.equals(action)
                    && vo.getOutline() != null
                    && vo.getOutline().getSlides() != null
                    && !vo.getOutline().getSlides().isEmpty()) {
                List<Map<String, Object>> compactSlides = new ArrayList<>(vo.getOutline().getSlides().size());
                for (PptOutlineDTO.SlideOutlineItem item : vo.getOutline().getSlides()) {
                    if (item == null) {
                        continue;
                    }
                    Map<String, Object> slideSummary = new LinkedHashMap<>(4);
                    slideSummary.put("pageIndex", item.getPageIndex());
                    slideSummary.put("title", item.getTitle());
                    slideSummary.put("keyPoints", item.getKeyPoints() != null ? item.getKeyPoints() : Collections.emptyList());
                    compactSlides.add(slideSummary);
                }
                summary.put("outline", compactSlides);
            }
            return JsonUtils.toJson(summary);
        } catch (Exception e) {
            return "{\"status\":\"" + vo.getStatus() + "\",\"deckId\":" + vo.getId() + "}";
        }
    }

    private static TurnPptContext requirePptContext(ToolCallParam param) {
        RuntimeContext rc = param != null ? param.getRuntimeContext() : null;
        return rc != null ? rc.get(TurnPptContext.class) : null;
    }

    private static String asString(Map<String, Object> input, String key) {
        Object val = input != null ? input.get(key) : null;
        return val != null ? String.valueOf(val).trim() : null;
    }

    private static Integer asInt(Map<String, Object> input, String key) {
        Object val = input != null ? input.get(key) : null;
        if (val instanceof Number n) {
            return n.intValue();
        }
        if (val instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private final class GeneratePptOutlineTool implements AgentTool {

        @Override
        public String getName() {
            return TOOL_GENERATE_OUTLINE;
        }

        @Override
        public String getDescription() {
            return "根据用户主题（及已上传的参考文档附件）生成结构化 PPT 大纲草稿，供用户在右侧画布确认或编辑。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(4);
            props.put("topic", Map.of("type", "string", "description", "PPT 演示主题与核心需求描述"));
            props.put("slideCount", Map.of("type", "integer", "description", "期望幻灯片页数（可选，建议 5-15 页）"));
            props.put("themeId", Map.of("type", "string", "description", "视觉主题 ID（可选：editorial「米白雅致」/ corporate「商务钴蓝」/ minimal「极简素墨」/ dark「深蓝科技」；优先结合内容与场景选择最契合的风格，无法明显区分时留空由系统默认主题兜底）"));
            return Map.of(
                    "type", "object",
                    "properties", props,
                    "required", List.of("topic"));
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                TurnPptContext ctx = requirePptContext(param);
                if (ctx == null) {
                    return ToolResultBlock.error("缺少 PPT 执行上下文");
                }
                Map<String, Object> input = param.getInput() != null ? param.getInput() : Collections.emptyMap();
                String topic = asString(input, "topic");
                if (topic == null || topic.isBlank()) {
                    return ToolResultBlock.error("topic 参数不能为空");
                }
                Integer slideCount = asInt(input, "slideCount");
                String themeId = asString(input, "themeId");
                PptOutlineGenerateParam outlineParam = PptOutlineGenerateParam.builder()
                        .userId(ctx.userId())
                        .conversationId(ctx.conversationId())
                        .turnId(ctx.turnId())
                        .topic(topic)
                        .slideCount(slideCount)
                        .themeId(themeId)
                        .attachmentIds(ctx.attachmentIds())
                        .build();
                PptDeckVO vo = pptWorkflowService.generateOutline(outlineParam, PptRunContext.from(ctx));
                return ToolResultBlock.text(toCompactResultJson(vo, TOOL_GENERATE_OUTLINE));
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    private final class GeneratePptDeckTool implements AgentTool {

        @Override
        public String getName() {
            return TOOL_GENERATE_DECK;
        }

        @Override
        public String getDescription() {
            return "基于当前会话已确认的 PPT 大纲并发生成完整幻灯片内容、渲染原生 .pptx 并归档供下载（若此前处于 PAUSED 状态则自动断点续做剩余页）。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(2);
            props.put("instruction", Map.of("type", "string", "description", "可选的整体风格、语气或重点补充说明"));
            return Map.of(
                    "type", "object",
                    "properties", props,
                    "required", List.of());
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                TurnPptContext ctx = requirePptContext(param);
                if (ctx == null) {
                    return ToolResultBlock.error("缺少 PPT 执行上下文");
                }
                Map<String, Object> input = param.getInput() != null ? param.getInput() : Collections.emptyMap();
                String instruction = asString(input, "instruction");
                PptDeckGenerateParam deckParam = PptDeckGenerateParam.builder()
                        .userId(ctx.userId())
                        .conversationId(ctx.conversationId())
                        .turnId(ctx.turnId())
                        .instruction(instruction)
                        .build();
                PptDeckVO vo = pptWorkflowService.generateDeck(deckParam, PptRunContext.from(ctx));
                return ToolResultBlock.text(toCompactResultJson(vo, TOOL_GENERATE_DECK));
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    private final class EditPptSlideTool implements AgentTool {

        @Override
        public String getName() {
            return TOOL_EDIT_SLIDE;
        }

        @Override
        public String getDescription() {
            return "对已生成 PPT 的指定页码执行内容重写、版式重构或增删图表/表格，并同步重渲染 .pptx 归档。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(4);
            props.put("pageIndex", Map.of("type", "integer", "description", "要修改的目标页码（从 1 开始）"));
            props.put("instruction", Map.of("type", "string", "description", "具体的单页修改或版式调整要求"));
            return Map.of(
                    "type", "object",
                    "properties", props,
                    "required", List.of("pageIndex", "instruction"));
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                TurnPptContext ctx = requirePptContext(param);
                if (ctx == null) {
                    return ToolResultBlock.error("缺少 PPT 执行上下文");
                }
                Map<String, Object> input = param.getInput() != null ? param.getInput() : Collections.emptyMap();
                Integer pageIndex = asInt(input, "pageIndex");
                String instruction = asString(input, "instruction");
                if (pageIndex == null || pageIndex < 1) {
                    return ToolResultBlock.error("pageIndex 必须为大于等于 1 的整数");
                }
                if (instruction == null || instruction.isBlank()) {
                    return ToolResultBlock.error("instruction 参数不能为空");
                }
                PptSlideRewriteParam rewriteParam = PptSlideRewriteParam.builder()
                        .userId(ctx.userId())
                        .conversationId(ctx.conversationId())
                        .pageIndex(pageIndex)
                        .instruction(instruction)
                        .build();
                PptDeckVO vo = pptWorkflowService.rewriteSlideByAgent(rewriteParam, PptRunContext.from(ctx));
                return ToolResultBlock.text(toCompactResultJson(vo, TOOL_EDIT_SLIDE));
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    private final class SwitchPptThemeTool implements AgentTool {

        @Override
        public String getName() {
            return TOOL_SWITCH_THEME;
        }

        @Override
        public String getDescription() {
            return "切换当前 PPT 的视觉主题（editorial「米白雅致」/ corporate「商务钴蓝」/ minimal「极简素墨」/ dark「深蓝科技」）；若已生成幻灯片则同步重渲染 .pptx。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(2);
            props.put("themeId", Map.of("type", "string", "description", "目标主题 ID：editorial「米白雅致」/ corporate「商务钴蓝」/ minimal「极简素墨」/ dark「深蓝科技」"));
            return Map.of(
                    "type", "object",
                    "properties", props,
                    "required", List.of("themeId"));
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                TurnPptContext ctx = requirePptContext(param);
                if (ctx == null) {
                    return ToolResultBlock.error("缺少 PPT 执行上下文");
                }
                Map<String, Object> input = param.getInput() != null ? param.getInput() : Collections.emptyMap();
                String themeId = asString(input, "themeId");
                if (themeId == null || themeId.isBlank()) {
                    return ToolResultBlock.error("themeId 参数不能为空");
                }
                PptAgentThemeSwitchParam switchParam = PptAgentThemeSwitchParam.builder()
                        .userId(ctx.userId())
                        .conversationId(ctx.conversationId())
                        .themeId(themeId)
                        .build();
                PptDeckVO vo = pptWorkflowService.switchThemeByAgent(switchParam, PptRunContext.from(ctx));
                return ToolResultBlock.text(toCompactResultJson(vo, TOOL_SWITCH_THEME));
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }
}
