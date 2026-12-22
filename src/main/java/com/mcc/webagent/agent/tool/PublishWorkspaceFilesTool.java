package com.mcc.webagent.agent.tool;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.util.ArtifactFileUtils;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.model.param.SaveWorkspaceFileParam;
import com.mcc.webagent.model.vo.WorkspaceFileArtifactVO;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 确定性工具 3（{@code publish_workspace_files}）：
 * 将沙箱内脚本生成的交付文件（图表、表格、PDF/DOCX、Markdown/HTML/代码等）做路径防穿越、
 * 批量软链逃逸检测与体积预检后拉取归档 MinIO，写入 {@code artifact(kind='workspace_file')} 并推送 SSE 事件。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Component
@RequiredArgsConstructor
public class PublishWorkspaceFilesTool implements AgentTool {

    public static final String TOOL_NAME = "publish_workspace_files";

    private static final Set<String> FORBIDDEN_PREFIXES = Set.of(
            ".skills-cache/", "node_modules/", ".git/", "dist/");

    private final ArtifactManager artifactManager;
    private final WebAgentProperties properties;

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return "将工作区内脚本生成的结果文件（图表、表格、PDF/DOCX、Markdown 报告或代码文件）安全提取并交付给用户在线预览与下载。";
    }

    @Override
    public Map<String, Object> getParameters() {
        Map<String, Object> itemProps = new LinkedHashMap<>(6);
        itemProps.put("path", Map.of("type", "string", "description", "相对于工作区根目录的文件路径，例如 output/chart.png"));
        itemProps.put("title", Map.of("type", "string", "description", "可选的展示标题"));
        itemProps.put("description", Map.of("type", "string", "description", "可选的一句话说明"));

        Map<String, Object> itemSchema = new LinkedHashMap<>(4);
        itemSchema.put("type", "object");
        itemSchema.put("properties", itemProps);
        itemSchema.put("required", List.of("path"));

        Map<String, Object> filesProp = new LinkedHashMap<>(4);
        filesProp.put("type", "array");
        filesProp.put("description", "待交付的文件列表（单轮最多 10 个）");
        filesProp.put("items", itemSchema);

        Map<String, Object> schema = new LinkedHashMap<>(4);
        schema.put("type", "object");
        schema.put("properties", Map.of("files", filesProp));
        schema.put("required", List.of("files"));
        return schema;
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> {
            RuntimeContext rc = param != null ? param.getRuntimeContext() : null;
            TurnExecutionContext turnCtx = rc != null ? rc.get(TurnExecutionContext.class) : null;
            AbstractFilesystem rawFs = rc != null ? rc.get(AbstractFilesystem.class) : null;
            if (turnCtx == null || !(rawFs instanceof AbstractSandboxFilesystem fs)) {
                return ToolResultBlock.error("沙箱执行上下文未就绪");
            }

            Map<String, Object> input = param.getInput() != null ? param.getInput() : Map.of();
            int maxPerTurn = properties.getSandbox().getMaxWorkspaceFilesPerTurn();
            long maxFileBytes = properties.getSandbox().getMaxWorkspaceFileBytes();
            AtomicInteger publishedCountInTurn = resolveTurnCounter(rc);

            List<RequestedFile> requested;
            try {
                requested = parseAndValidateRequests(input, publishedCountInTurn.get(), maxPerTurn);
            } catch (IllegalArgumentException e) {
                return ToolResultBlock.error(e.getMessage());
            }

            turnCtx.eventMapper().emitStatus(EventSourceEnum.MAIN, "正在提取并归档工作区产物文件…");

            String verifyError = verifyContainerFiles(fs, rc, requested, maxFileBytes);
            if (verifyError != null) {
                return ToolResultBlock.error(verifyError);
            }

            List<String> relativePaths = requested.stream().map(RequestedFile::relativePath).toList();
            List<FileDownloadResponse> downloads = fs.downloadFiles(rc, relativePaths);
            if (downloads == null || downloads.size() != requested.size()) {
                return ToolResultBlock.error("从沙箱提取文件字节流失败");
            }

            List<Map<String, Object>> publishedResult = new ArrayList<>(requested.size());
            for (int i = 0; i < requested.size(); i++) {
                RequestedFile req = requested.get(i);
                FileDownloadResponse dl = downloads.get(i);
                if (dl == null || !dl.isSuccess() || dl.content() == null) {
                    return ToolResultBlock.error("下载文件失败: " + req.relativePath());
                }
                publishedResult.add(archiveAndEmit(turnCtx, req, dl.content(), publishedCountInTurn));
            }

            Map<String, Object> response = new LinkedHashMap<>(4);
            response.put("success", Boolean.TRUE);
            response.put("artifacts", publishedResult);
            return ToolResultBlock.text(JsonUtils.toJsonOrFallback(response, "{\"success\":true}"));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private static AtomicInteger resolveTurnCounter(RuntimeContext rc) {
        AtomicInteger counter = rc.get(AtomicInteger.class);
        if (counter == null) {
            counter = new AtomicInteger(0);
            rc.put(AtomicInteger.class, counter);
        }
        return counter;
    }

    private List<RequestedFile> parseAndValidateRequests(
            Map<String, Object> input, int alreadyPublished, int maxPerTurn) {
        Object rawFiles = input.get("files");
        if (!(rawFiles instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException("files 必须是非空数组");
        }
        if (alreadyPublished + list.size() > maxPerTurn) {
            throw new IllegalArgumentException("单轮最多交付 " + maxPerTurn + " 个工作区文件");
        }
        List<RequestedFile> requested = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof Map<?, ?> map) || map.get("path") == null) {
                throw new IllegalArgumentException("files[" + i + "] 必须为包含 path 字段的对象");
            }
            String relPath;
            try {
                relPath = validateRelativePublishPath(String.valueOf(map.get("path")));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("files[" + i + "] " + e.getMessage(), e);
            }
            String title = map.get("title") != null ? String.valueOf(map.get("title")).trim() : null;
            String desc = map.get("description") != null ? String.valueOf(map.get("description")).trim() : null;
            requested.add(new RequestedFile(relPath, title, desc));
        }
        return requested;
    }

    private String verifyContainerFiles(
            AbstractSandboxFilesystem fs, RuntimeContext rc, List<RequestedFile> requested, long maxFileBytes) {
        StringBuilder cmd = new StringBuilder(256);
        cmd.append("python3 -c ")
                .append(singleQuote("import os, sys\n"
                        + "limit = int(sys.argv[1])\n"
                        + "root = os.path.realpath('.')\n"
                        + "prefix = root if root.endswith('/') else root + '/'\n"
                        + "for p in sys.argv[2:]:\n"
                        + "    real = os.path.realpath(p)\n"
                        + "    if not real.startswith(prefix):\n"
                        + "        print('SYMLINK_ESCAPE:' + p); sys.exit(2)\n"
                        + "    if not os.path.isfile(real):\n"
                        + "        print('NOT_A_FILE:' + p); sys.exit(3)\n"
                        + "    sz = os.path.getsize(real)\n"
                        + "    if sz <= 0:\n"
                        + "        print('EMPTY_FILE:' + p); sys.exit(4)\n"
                        + "    if sz > limit:\n"
                        + "        print('TOO_LARGE:' + p); sys.exit(5)\n"))
                .append(' ').append(maxFileBytes);
        for (RequestedFile req : requested) {
            cmd.append(' ').append(singleQuote(req.relativePath()));
        }

        ExecuteResponse resp = fs.execute(rc, cmd.toString(), 20);
        if (resp != null && resp.isSuccess()) {
            return null;
        }
        String out = resp != null && resp.output() != null ? resp.output() : "";
        if (out.contains("SYMLINK_ESCAPE:")) {
            return "禁止通过软链接导出工作区以外的文件";
        }
        if (out.contains("EMPTY_FILE:")) {
            return "目标文件为空，无法交付";
        }
        if (out.contains("TOO_LARGE:")) {
            return "文件超过单文件体积上限 (" + maxFileBytes + " bytes)";
        }
        return "目标文件不存在或不是常规文件";
    }

    private Map<String, Object> archiveAndEmit(
            TurnExecutionContext turnCtx, RequestedFile req, byte[] content, AtomicInteger publishedCountInTurn) {
        String filename = extractFilename(req.relativePath());
        String ext = ArtifactFileUtils.extractExtension(filename);
        String contentType = ArtifactFileUtils.resolveContentType(ext, content);
        String previewMode = ArtifactFileUtils.resolvePreviewMode(ext);

        WorkspaceFileArtifactVO vo = artifactManager.insertWorkspaceFile(
                SaveWorkspaceFileParam.builder()
                        .userId(turnCtx.userId())
                        .conversationId(turnCtx.conversationId())
                        .turnId(turnCtx.turnId())
                        .sourcePath(req.relativePath())
                        .filename(filename)
                        .title(req.title())
                        .description(req.description())
                        .contentType(contentType)
                        .extension(ext)
                        .previewMode(previewMode)
                        .content(content)
                        .build());
        publishedCountInTurn.incrementAndGet();

        Map<String, Object> meta = new LinkedHashMap<>(8);
        meta.put("filename", vo.getFilename());
        meta.put("sourcePath", vo.getSourcePath());
        meta.put("contentType", vo.getContentType());
        meta.put("sizeBytes", vo.getSizeBytes());
        meta.put("extension", vo.getExtension());
        meta.put("previewMode", vo.getPreviewMode());
        if (vo.getDescription() != null) {
            meta.put("description", vo.getDescription());
        }

        turnCtx.eventMapper().emitArtifactUpdate(
                vo.getArtifactId(),
                ArtifactKindEnum.WORKSPACE_FILE,
                ArtifactStatusEnum.READY,
                vo.getTitle(),
                null,
                null,
                vo.getPreviewUrl(),
                vo.getDownloadUrl(),
                meta);

        Map<String, Object> item = new LinkedHashMap<>(6);
        item.put("artifactId", vo.getArtifactId());
        item.put("filename", vo.getFilename());
        item.put("title", vo.getTitle());
        item.put("sizeBytes", vo.getSizeBytes());
        item.put("previewUrl", vo.getPreviewUrl());
        item.put("downloadUrl", vo.getDownloadUrl());
        return item;
    }

    public static String validateRelativePublishPath(String rawPath) {
        String normalized = BatchWriteFilesTool.normalizeWorkspacePath(rawPath, false);
        if (".".equals(normalized)) {
            throw new IllegalArgumentException("路径必须指向具体文件: " + rawPath);
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        for (String forbidden : FORBIDDEN_PREFIXES) {
            if (lower.startsWith(forbidden) || lower.equals(forbidden.substring(0, forbidden.length() - 1))) {
                throw new IllegalArgumentException("禁止导出受保护目录文件: " + rawPath);
            }
        }
        String name = extractFilename(lower);
        if (".env".equals(name) || name.startsWith(".env.")) {
            throw new IllegalArgumentException("禁止导出环境变量敏感文件: " + rawPath);
        }
        return normalized;
    }

    private static String extractFilename(String relativePath) {
        int slash = relativePath.lastIndexOf('/');
        return slash >= 0 ? relativePath.substring(slash + 1) : relativePath;
    }

    private static String singleQuote(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    private record RequestedFile(String relativePath, String title, String description) {
    }
}
