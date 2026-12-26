package com.mcc.webagent.agent.tool;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.util.JsonUtils;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Chat 模式 Web 端内联交互式 HTML/SVG 卡片渲染工具（{@code render_interactive_widget}），
 * 负责将模型生成的单文件交互组件通过标准 {@code artifact_update} 事件推送至前端沙箱渲染并持久化至消息块。
 *
 * @author web-agent
 * @since 2026-12-26
 */
@Component
public class RenderInteractiveWidgetTool implements AgentTool {

    public static final String TOOL_NAME = "render_interactive_widget";

    static final int MAX_CODE_CHARS = 65_536;
    static final int MIN_HEIGHT_HINT = 160;
    static final int MAX_HEIGHT_HINT = 640;
    static final int DEFAULT_HEIGHT_HINT = 380;
    private static final int MAX_TITLE_CHARS = 80;

    private static final AtomicInteger WIDGET_SEQ = new AtomicInteger(0);

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return "在 Web 对话流中渲染可交互 HTML/SVG 小组件（如计算器、参数模拟器、交互图表、算法/原理动态演示、对比工具）。"
                + "传入自包含单文件 HTML/CSS/SVG/JS（禁止外链 CDN 与网络请求），优先使用原生 SVG/Canvas 与 --wa-* 主题变量。";
    }

    @Override
    public Map<String, Object> getParameters() {
        Map<String, Object> props = new LinkedHashMap<>(8);
        props.put("title", Map.of(
                "type", "string",
                "description", "组件简短标题（4~24 字，如“房贷等额本息与等额本金对比计算器”）"));
        props.put("widgetType", Map.of(
                "type", "string",
                "enum", List.of("html", "svg"),
                "description", "组件类型：html（默认）或 svg"));
        props.put("heightHint", Map.of(
                "type", "integer",
                "description", "初始推荐高度（像素，160~640，默认 380）"));
        props.put("code", Map.of(
                "type", "string",
                "description", "自包含交互组件代码片段（上限 64KB）"));

        Map<String, Object> schema = new LinkedHashMap<>(4);
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("title", "code"));
        return schema;
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> execute(param));
    }

    ToolResultBlock execute(ToolCallParam param) {
        Map<String, Object> input = param != null && param.getInput() != null ? param.getInput() : Map.of();
        String rawTitle = input.get("title") != null ? String.valueOf(input.get("title")).trim() : "";
        String rawCode = input.get("code") != null ? String.valueOf(input.get("code")).trim() : "";
        String widgetType = normalizeWidgetType(input.get("widgetType"));
        int heightHint = parseHeightHint(input.get("heightHint"));

        if (rawTitle.isBlank()) {
            return ToolResultBlock.error("title 参数不能为空");
        }
        if (rawCode.isBlank()) {
            return ToolResultBlock.error("code 参数不能为空");
        }
        if (rawCode.length() > MAX_CODE_CHARS) {
            return ToolResultBlock.error("code 体积超过 64KB 上限（当前 " + rawCode.length() + " 字符）");
        }

        RuntimeContext rc = param != null ? param.getRuntimeContext() : null;
        AgentEventMapper mapper = resolveEventMapper(rc);
        if (mapper == null) {
            return ToolResultBlock.error("当前会话事件上下文未就绪");
        }

        String title = rawTitle.length() > MAX_TITLE_CHARS ? rawTitle.substring(0, MAX_TITLE_CHARS) : rawTitle;
        String callId = (param != null && param.getToolUseBlock() != null) ? param.getToolUseBlock().getId() : null;
        long widgetArtifactId = mapper.claimWidgetArtifactId(callId);

        Map<String, Object> meta = new LinkedHashMap<>(4);
        meta.put("widgetType", widgetType);
        meta.put("heightHint", heightHint);
        meta.put("code", rawCode);

        mapper.emitArtifactUpdate(
                widgetArtifactId,
                ArtifactKindEnum.INLINE_WIDGET,
                ArtifactStatusEnum.READY,
                title,
                null,
                null,
                null,
                null,
                meta);

        Map<String, Object> ack = new LinkedHashMap<>(8);
        ack.put("success", Boolean.TRUE);
        ack.put("widgetId", widgetArtifactId);
        ack.put("title", title);
        ack.put("widgetType", widgetType);
        ack.put("heightHint", heightHint);
        ack.put("note", "交互组件已渲染完成。正文仅用 1~2 句简短中文说明用法或重点，不要贴源码或长篇复述。");
        return ToolResultBlock.text(JsonUtils.toJsonOrFallback(ack, "{\"success\":true}"));
    }

    private static AgentEventMapper resolveEventMapper(RuntimeContext rc) {
        if (rc == null) {
            return null;
        }
        AgentEventMapper direct = rc.get(AgentEventMapper.class);
        if (direct != null) {
            return direct;
        }
        TurnExecutionContext turnCtx = rc.get(TurnExecutionContext.class);
        return turnCtx != null ? turnCtx.eventMapper() : null;
    }

    private static String normalizeWidgetType(Object raw) {
        if (raw == null) {
            return "html";
        }
        String normalized = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        return "svg".equals(normalized) ? "svg" : "html";
    }

    private static int parseHeightHint(Object raw) {
        if (raw == null) {
            return DEFAULT_HEIGHT_HINT;
        }
        int parsed;
        if (raw instanceof Number n) {
            parsed = n.intValue();
        } else {
            try {
                parsed = Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException e) {
                return DEFAULT_HEIGHT_HINT;
            }
        }
        return Math.max(MIN_HEIGHT_HINT, Math.min(MAX_HEIGHT_HINT, parsed));
    }

    public static long nextWidgetArtifactId() {
        long millis = System.currentTimeMillis();
        int seq = WIDGET_SEQ.incrementAndGet() & 0x3FF;
        return (millis << 10) | seq;
    }
}
