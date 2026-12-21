package com.mcc.webagent.agent.tool;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 沙箱批量写入工具（{@code write_files}）：
 * 补充 AgentScope 原生 {@code FilesystemTool}（已内置 {@code read_file / write_file / edit_file / list_files / grep_files / glob_files}）
 * 所缺失的多文件一次性批量落盘能力，无状态、直接通过 {@link RuntimeContext} 获取当前沙箱文件系统。
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Component
public class BatchWriteFilesTool implements TaskAgentTool {

    public static final String TOOL_NAME = "write_files";

    private static final int MAX_BATCH_WRITE_FILES = 20;
    private static final List<String> KNOWN_WORKSPACE_ROOTS = List.of("/workspace", "/tmp/workspace");
    private static final Set<String> FORBIDDEN_DIR_PREFIXES = Set.of(
            "node_modules/", "dist/", ".git/", ".skills-cache/", "uploads/");

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return "一次调用批量创建或覆写多个工作区文件（最多 20 个，自动创建父目录）。同时写入多个脚本、数据或 Vue 组件文件时优先使用以提速。";
    }

    @Override
    public Map<String, Object> getParameters() {
        Map<String, Object> itemProps = new LinkedHashMap<>(4);
        itemProps.put("path", Map.of("type", "string", "description", "相对于工作区根目录的文件路径"));
        itemProps.put("content", Map.of("type", "string", "description", "完整文件内容（UTF-8）"));

        Map<String, Object> filesProp = new LinkedHashMap<>(4);
        filesProp.put("type", "array");
        filesProp.put("description", "待写入的文件列表");
        filesProp.put("items", Map.of(
                "type", "object",
                "properties", itemProps,
                "required", List.of("path", "content")));

        Map<String, Object> schema = new LinkedHashMap<>(4);
        schema.put("type", "object");
        schema.put("properties", Map.of("files", filesProp));
        schema.put("required", List.of("files"));
        return schema;
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> {
            Map<String, Object> input = param != null && param.getInput() != null ? param.getInput() : Map.of();
            Object rawFiles = input.get("files");
            if (!(rawFiles instanceof List<?> list) || list.isEmpty()) {
                return ToolResultBlock.error("files 必须是非空数组");
            }
            if (list.size() > MAX_BATCH_WRITE_FILES) {
                return ToolResultBlock.error("单次批量写入最多支持 " + MAX_BATCH_WRITE_FILES + " 个文件");
            }

            List<Map.Entry<String, byte[]>> entries = new ArrayList<>(list.size());
            for (int i = 0; i < list.size(); i++) {
                if (!(list.get(i) instanceof Map<?, ?> item) || item.get("path") == null || item.get("content") == null) {
                    return ToolResultBlock.error("files[" + i + "] 必须为包含 path 与 content 的对象");
                }
                String relativePath;
                try {
                    relativePath = normalizeWorkspacePath(String.valueOf(item.get("path")), true);
                } catch (IllegalArgumentException e) {
                    return ToolResultBlock.error("files[" + i + "] " + e.getMessage());
                }
                entries.add(Map.entry(relativePath, String.valueOf(item.get("content")).getBytes(StandardCharsets.UTF_8)));
            }

            RuntimeContext rc = param != null ? param.getRuntimeContext() : null;
            AbstractSandboxFilesystem fs = rc != null ? rc.get(AbstractSandboxFilesystem.class) : null;
            if (fs == null) {
                return ToolResultBlock.error("沙箱文件系统未就绪");
            }

            List<FileUploadResponse> responses = fs.uploadFiles(rc, entries);
            List<String> errors = new ArrayList<>();
            if (responses != null) {
                for (FileUploadResponse resp : responses) {
                    if (resp != null && !resp.isSuccess()) {
                        errors.add(resp.path() + ": " + resp.error());
                    }
                }
            }
            if (!errors.isEmpty()) {
                return ToolResultBlock.error("部分文件写入失败: " + String.join("; ", errors));
            }

            StringBuilder summary = new StringBuilder("批量写入成功（共 ").append(entries.size()).append(" 个文件）：\n");
            for (Map.Entry<String, byte[]> entry : entries) {
                summary.append("- ").append(entry.getKey()).append(" (").append(entry.getValue().length).append(" bytes)\n");
            }
            return ToolResultBlock.text(summary.toString().trim());
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * 校验并规范化 {@code /workspace} 内的相对路径（防路径穿越、防越界绝对路径、写场景防覆盖只读目录与敏感文件）。
     */
    public static String normalizeWorkspacePath(String rawPath, boolean forWrite) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("path 不能为空");
        }
        String unix = rawPath.trim().replace('\\', '/');
        if (unix.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("path 包含非法空字符");
        }
        if (unix.startsWith("/")) {
            String stripped = null;
            for (String root : KNOWN_WORKSPACE_ROOTS) {
                if (unix.equals(root)) {
                    stripped = ".";
                    break;
                }
                if (unix.startsWith(root + "/")) {
                    stripped = unix.substring(root.length() + 1);
                    break;
                }
            }
            if (stripped == null) {
                throw new IllegalArgumentException("禁止访问工作区以外的绝对路径: " + rawPath);
            }
            unix = stripped;
        }

        String normalized = Path.of(unix).normalize().toString().replace('\\', '/');
        if ("..".equals(normalized) || normalized.startsWith("../")) {
            throw new IllegalArgumentException("禁止路径穿越: " + rawPath);
        }
        if (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }

        if (forWrite) {
            if (normalized.isEmpty() || ".".equals(normalized)) {
                throw new IllegalArgumentException("写入路径必须指向具体文件: " + rawPath);
            }
            String lower = normalized.toLowerCase(Locale.ROOT);
            for (String prefix : FORBIDDEN_DIR_PREFIXES) {
                if (lower.startsWith(prefix) || lower.equals(prefix.substring(0, prefix.length() - 1))) {
                    throw new IllegalArgumentException("禁止直接写入受保护只读目录: " + normalized);
                }
            }
            String fileName = lower.contains("/") ? lower.substring(lower.lastIndexOf('/') + 1) : lower;
            if (".env".equals(fileName) || fileName.startsWith(".env.")) {
                throw new IllegalArgumentException("禁止创建或修改环境变量文件: " + normalized);
            }
        }
        return normalized.isEmpty() ? "." : normalized;
    }
}
