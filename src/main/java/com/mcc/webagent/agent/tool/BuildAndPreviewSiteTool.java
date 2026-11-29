package com.mcc.webagent.agent.tool;

import com.mcc.webagent.agent.context.TurnBuildContext;
import com.mcc.webagent.service.WebBuilderService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仅注册在 {@code web_app} 模式主 Agent 上的受控 Java 工具，
 * 负责将站点构建与预览落盘委派给隔离的 Runtime B（{@link WebBuilderService}）。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
public class BuildAndPreviewSiteTool implements AgentTool {

    /**
     * 工具注册名称。
     */
    public static final String TOOL_NAME = "build_and_preview_site";

    private static final String PARAM_INSTRUCTION = "instruction";
    private static final String PARAM_TITLE = "title";

    private final WebBuilderService webBuilderService;

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return "在隔离 Docker 沙箱中构建或更新当前工作区的 Vue 3 + Vite + Tailwind 应用，校验生产构建产物并发布不可变预览版本。仅当用户明确要求创建、构建、修改或修复网页应用时调用。";
    }

    @Override
    public Map<String, Object> getParameters() {
        Map<String, Object> instructionProp = new LinkedHashMap<>(4);
        instructionProp.put("type", "string");
        instructionProp.put("description", "清晰完整的应用需求或修改说明，禁止夹带无关个人隐私备忘。");

        Map<String, Object> titleProp = new LinkedHashMap<>(4);
        titleProp.put("type", "string");
        titleProp.put("description", "简洁的应用标题（可选）。");

        Map<String, Object> props = new LinkedHashMap<>(4);
        props.put(PARAM_INSTRUCTION, instructionProp);
        props.put(PARAM_TITLE, titleProp);

        Map<String, Object> schema = new LinkedHashMap<>(4);
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of(PARAM_INSTRUCTION));
        return schema;
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> {
            RuntimeContext runtimeContext = param.getRuntimeContext();
            TurnBuildContext buildCtx = runtimeContext != null ? runtimeContext.get(TurnBuildContext.class) : null;
            if (buildCtx == null) {
                return ToolResultBlock.error("缺少构建上下文，无法启动 web_app 构建器");
            }
            Map<String, Object> input = param.getInput() != null ? param.getInput() : Collections.emptyMap();
            String instruction = input.get(PARAM_INSTRUCTION) != null
                    ? String.valueOf(input.get(PARAM_INSTRUCTION)).trim()
                    : "";
            String title = input.get(PARAM_TITLE) != null
                    ? String.valueOf(input.get(PARAM_TITLE)).trim()
                    : null;
            if (instruction.isEmpty()) {
                return ToolResultBlock.error("instruction 参数不能为空");
            }
            String jsonResult = webBuilderService.buildAndStage(buildCtx, instruction, title);
            return ToolResultBlock.text(jsonResult);
        }).subscribeOn(Schedulers.boundedElastic());
    }
}
