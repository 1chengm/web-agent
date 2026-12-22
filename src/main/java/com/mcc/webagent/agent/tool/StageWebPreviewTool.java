package com.mcc.webagent.agent.tool;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.sandbox.SandboxArchivePolicy;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.DistValidationDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.dto.StagePreviewDTO;
import com.mcc.webagent.model.dto.StagePreviewResultDTO;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.service.SiteService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileDownloadResponse;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 确定性工具 2（{@code stage_web_preview}）：
 * 在当前容器内执行 {@code pnpm run build}、打包下载 {@code dist.tar.gz} 与 {@code src.tar.gz}、
 * 调用纯 Java {@link PublishService#validateDistArchive} 校验，校验通过后落盘不可变预览版并推送 SSE 事件。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Component
@RequiredArgsConstructor
public class StageWebPreviewTool implements AgentTool {

    public static final String TOOL_NAME = "stage_web_preview";
    private static final int PACK_TIMEOUT_SECONDS = 60;

    private final SiteService siteService;
    private final PublishService publishService;
    private final WebAgentProperties properties;

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return "执行 Vue 网页应用构建（pnpm run build）、纯 Java 安全与路径校验并生成不可变在线预览版本。校验失败时会返回具体错误列表，请在当前容器修复后重新调用。";
    }

    @Override
    public Map<String, Object> getParameters() {
        Map<String, Object> props = new LinkedHashMap<>(4);
        props.put("title", Map.of("type", "string", "description", "可选的网页应用标题"));
        props.put("summary", Map.of("type", "string", "description", "可选的本轮修改摘要"));

        Map<String, Object> schema = new LinkedHashMap<>(4);
        schema.put("type", "object");
        schema.put("properties", props);
        return schema;
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> {
            Map<String, Object> input = param != null && param.getInput() != null ? param.getInput() : Map.of();
            String title = input.get("title") != null ? String.valueOf(input.get("title")).trim() : null;
            String summary = input.get("summary") != null ? String.valueOf(input.get("summary")).trim() : null;

            RuntimeContext rc = param != null ? param.getRuntimeContext() : null;
            TurnExecutionContext turnCtx = rc != null ? rc.get(TurnExecutionContext.class) : null;
            AbstractFilesystem rawFs = rc != null ? rc.get(AbstractFilesystem.class) : null;
            if (turnCtx == null || !(rawFs instanceof AbstractSandboxFilesystem fs)) {
                return ToolResultBlock.error("沙箱执行上下文未就绪");
            }

            Long siteId = resolveSiteId(turnCtx);
            if (siteId == null) {
                return ToolResultBlock.error("当前会话尚未初始化 Vue 网页应用，请先调用 init_web_app 初始化工程后再构建预览");
            }

            turnCtx.eventMapper().emitStatus(EventSourceEnum.MAIN, "正在构建 Vue 应用并校验产物…");
            int buildTimeout = Math.max(30, properties.getSandbox().getExecTimeoutSeconds());
            ExecuteResponse buildResp = fs.execute(
                    rc, "set -e\npnpm run build\ntest -f dist/index.html\n", buildTimeout);
            if (buildResp == null || !buildResp.isSuccess()) {
                Map<String, Object> err = new LinkedHashMap<>(4);
                err.put("success", Boolean.FALSE);
                err.put("error", "pnpm run build 失败，请根据编译报错修复源码后重试");
                err.put("buildOutput", buildResp != null ? buildResp.output() : "null response");
                return ToolResultBlock.text(JsonUtils.toJsonOrFallback(err, "{\"success\":false}"));
            }

            String packCmd = "set -e\nrm -f /tmp/dist.tar.gz /tmp/src.tar.gz\n"
                    + "tar -czf /tmp/dist.tar.gz -C dist .\n"
                    + "tar -czf /tmp/src.tar.gz" + SandboxArchivePolicy.buildTarExcludeFlags(true) + " -C . .\n";
            ExecuteResponse packResp = fs.execute(rc, packCmd, PACK_TIMEOUT_SECONDS);
            if (packResp == null || !packResp.isSuccess()) {
                return ToolResultBlock.error("打包构建产物失败：" + (packResp != null ? packResp.output() : "null"));
            }

            List<FileDownloadResponse> downloads = fs.downloadFiles(rc, List.of("/tmp/dist.tar.gz", "/tmp/src.tar.gz"));
            try {
                fs.execute(rc, "rm -f /tmp/dist.tar.gz /tmp/src.tar.gz", 15);
            } catch (Exception ignored) {
                // 临时归档清理失败不影响主流程
            }
            if (downloads == null || downloads.size() < 2
                    || !downloads.get(0).isSuccess() || downloads.get(0).content() == null) {
                return ToolResultBlock.error("从沙箱下载 dist.tar.gz 失败");
            }
            byte[] distTarGz = downloads.get(0).content();
            byte[] srcTarGz = (downloads.get(1).isSuccess() && downloads.get(1).content() != null)
                    ? downloads.get(1).content()
                    : new byte[0];

            DistValidationDTO validation = publishService.validateDistArchive(distTarGz);
            if (!validation.isValid()) {
                Map<String, Object> invalid = new LinkedHashMap<>(4);
                invalid.put("success", Boolean.FALSE);
                invalid.put("error", "产物安全/路径校验未通过，请修复以下全部问题后重新调用 stage_web_preview");
                invalid.put("validationErrors", validation.getErrors());
                return ToolResultBlock.text(JsonUtils.toJsonOrFallback(invalid, "{\"success\":false}"));
            }

            return stageAndEmit(turnCtx, siteId, title, summary, distTarGz, srcTarGz);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private Long resolveSiteId(TurnExecutionContext turnCtx) {
        if (turnCtx.siteId() != null) {
            return turnCtx.siteId();
        }
        SiteDTO existing = siteService.findByConversationId(turnCtx.conversationId());
        return existing != null ? existing.getId() : null;
    }

    private ToolResultBlock stageAndEmit(
            TurnExecutionContext turnCtx,
            Long siteId,
            String title,
            String summary,
            byte[] distTarGz,
            byte[] srcTarGz) {
        turnCtx.eventMapper().emitStatus(EventSourceEnum.MAIN, "正在生成不可变预览版本…");
        StagePreviewResultDTO staged = publishService.stagePreview(StagePreviewDTO.builder()
                .userId(turnCtx.userId())
                .siteId(siteId)
                .conversationId(turnCtx.conversationId())
                .turnId(turnCtx.turnId())
                .title(title)
                .distTarGz(distTarGz)
                .srcTarGz(srcTarGz)
                .build());

        Map<String, Object> meta = new LinkedHashMap<>(4);
        meta.put("siteId", staged.getSiteId());
        meta.put("canPublish", Boolean.TRUE);
        meta.put("fileCount", staged.getFileCount());

        turnCtx.eventMapper().emitArtifactUpdate(
                staged.getArtifactId(),
                ArtifactKindEnum.WEB_APP,
                ArtifactStatusEnum.READY,
                staged.getTitle(),
                staged.getSiteId(),
                staged.getVersion(),
                staged.getPreviewUrl(),
                null,
                meta);

        Map<String, Object> result = new LinkedHashMap<>(8);
        result.put("success", Boolean.TRUE);
        result.put("siteId", staged.getSiteId());
        result.put("version", staged.getVersion());
        result.put("artifactId", staged.getArtifactId());
        result.put("previewUrl", staged.getPreviewUrl());
        result.put("title", staged.getTitle());
        result.put("summary", (summary != null && !summary.isBlank())
                ? summary
                : "应用已构建完成并生成预览版本 v" + staged.getVersion());
        return ToolResultBlock.text(JsonUtils.toJsonOrFallback(result, "{\"success\":true}"));
    }
}
