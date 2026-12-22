package com.mcc.webagent.agent.tool;

import com.mcc.webagent.agent.builder.VueTemplateInitializer;
import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.service.SiteService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 确定性工具 1（{@code init_web_app}）：
 * 按需为当前 Task 会话懒创建/绑定 {@code site} 记录，并幂等拷贝 {@code /opt/vue-starter} 骨架与离线 {@code pnpm} 依赖。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Component
@RequiredArgsConstructor
public class InitWebAppTool implements AgentTool {

    public static final String TOOL_NAME = "init_web_app";

    private final SiteService siteService;
    private final VueTemplateInitializer templateInitializer;

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return "按需初始化 Vue 3 + Vite + Tailwind 网页应用工程（幂等）：首次调用时懒创建站点记录，拷入预热 Vue 骨架与离线依赖；仅当用户明确要求创建或改造交互式网页应用时调用。";
    }

    @Override
    public Map<String, Object> getParameters() {
        Map<String, Object> titleProp = new LinkedHashMap<>(2);
        titleProp.put("type", "string");
        titleProp.put("description", "可选的网页应用标题（简短中文或英文名称）");

        Map<String, Object> schema = new LinkedHashMap<>(4);
        schema.put("type", "object");
        schema.put("properties", Map.of("title", titleProp));
        return schema;
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> {
            Map<String, Object> input = param != null && param.getInput() != null ? param.getInput() : Map.of();
            String title = input.get("title") != null ? String.valueOf(input.get("title")).trim() : null;

            RuntimeContext rc = param != null ? param.getRuntimeContext() : null;
            TurnExecutionContext turnCtx = rc != null ? rc.get(TurnExecutionContext.class) : null;
            AbstractFilesystem rawFs = rc != null ? rc.get(AbstractFilesystem.class) : null;
            if (turnCtx == null || !(rawFs instanceof AbstractSandboxFilesystem fs)) {
                return ToolResultBlock.error("沙箱执行上下文未就绪");
            }
            turnCtx.eventMapper().emitStatus(EventSourceEnum.MAIN, "正在初始化 Vue 3 网页应用工程与离线依赖…");

            SiteDTO site = siteService.findByConversationId(turnCtx.conversationId());
            if (site == null) {
                site = siteService.createForConversation(turnCtx.userId(), turnCtx.conversationId(), title);
            }
            templateInitializer.ensureInitialized(fs, rc);

            Map<String, Object> out = new LinkedHashMap<>(6);
            out.put("success", Boolean.TRUE);
            out.put("siteId", site.getId());
            out.put("workspace", ".");
            out.put("message", "Vue 3 + Vite + Tailwind 工作区已就绪（请严格按 scaffoldGuide 批量写入业务源码后调用 stage_web_preview 发布预览）");
            out.put("scaffoldGuide", AgentPromptConstant.VUE_SCAFFOLD_GUIDE);
            return ToolResultBlock.text(JsonUtils.toJsonOrFallback(out, "{\"success\":true}"));
        }).subscribeOn(Schedulers.boundedElastic());
    }
}
