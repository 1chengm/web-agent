package com.mcc.webagent.agent.task;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.filesystem.model.EditResult;
import io.agentscope.harness.agent.filesystem.model.FileData;
import io.agentscope.harness.agent.filesystem.model.FileInfo;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import io.agentscope.harness.agent.filesystem.model.GrepMatch;
import io.agentscope.harness.agent.filesystem.model.GrepResult;
import io.agentscope.harness.agent.filesystem.model.LsResult;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/**
 * 通用 Task 模式专用沙箱文件工具集，配合 {@code HarnessAgent.Builder.disableFilesystemTools()} 替换框架默认文件工具。
 * <ol>
 *   <li>支持单文件覆写（{@code write_file}）、单次最多 20 文件批量写（{@code write_files}）、精确编辑、读取、列目录与全文搜索；</li>
 *   <li>共享公平互斥锁 {@link ReentrantLock} 消除并发读写竞态；</li>
 *   <li>严格只读保护 {@code .skills-cache/} 防 Prompt 注入篡改 Skill 脚本，且仅在检测到 Vue 工程已初始化时动态锁定骨架基线文件。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-19
 */
public final class TaskFilesystemTools {

    public static final String TOOL_WRITE_FILE = "write_file";
    public static final String TOOL_WRITE_FILES = "write_files";
    public static final String TOOL_EDIT_FILE = "edit_file";
    public static final String TOOL_READ_FILE = "read_file";
    public static final String TOOL_LIST_FILES = "list_files";
    public static final String TOOL_GREP_FILES = "grep_files";

    private static final int MAX_BATCH_WRITE_FILES = 20;
    private static final int MAX_READ_CHARS = 40_000;
    private static final int MAX_LIST_ENTRIES = 200;
    private static final int MAX_GREP_MATCHES = 100;
    private static final String WORKSPACE_PREFIX = "/workspace/";

    private static final Set<String> LOCKED_VUE_SCAFFOLD_FILES = Set.of(
            "vite.config.ts",
            "vite-plugin-wa-source-tagger.ts",
            "tsconfig.json",
            "tailwind.config.js",
            "postcss.config.js",
            "src/main.ts",
            "pnpm-lock.yaml");

    private static final Set<String> FORBIDDEN_DIR_PREFIXES = Set.of(
            "node_modules/",
            "dist/",
            ".git/",
            ".skills-cache/",
            "uploads/");

    private TaskFilesystemTools() {
    }

    public static Toolkit createToolkit(AbstractSandboxFilesystem fs, BooleanSupplier vueScaffoldLockActive) {
        Objects.requireNonNull(fs, "fs must not be null");
        BooleanSupplier lockCheck = vueScaffoldLockActive != null ? vueScaffoldLockActive : () -> false;
        ReentrantLock mutationLock = new ReentrantLock(true);
        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(new WriteFileTool(fs, mutationLock, lockCheck));
        toolkit.registerAgentTool(new WriteFilesTool(fs, mutationLock, lockCheck));
        toolkit.registerAgentTool(new EditFileTool(fs, mutationLock, lockCheck));
        toolkit.registerAgentTool(new ReadFileTool(fs));
        toolkit.registerAgentTool(new ListFilesTool(fs));
        toolkit.registerAgentTool(new GrepFilesTool(fs));
        return toolkit;
    }

    public static String normalizeAndValidatePath(String rawPath, boolean forWrite, boolean vueScaffoldLocked) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("path 不能为空");
        }
        String unix = rawPath.trim().replace('\\', '/');
        if (unix.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("path 包含非法空字符");
        }
        if (unix.startsWith(WORKSPACE_PREFIX)) {
            unix = unix.substring(WORKSPACE_PREFIX.length());
        } else if ("/workspace".equals(unix)) {
            unix = ".";
        } else if (unix.startsWith("/")) {
            throw new IllegalArgumentException("禁止访问 /workspace 以外的绝对路径: " + rawPath);
        }

        String normalized = Path.of(unix).normalize().toString().replace('\\', '/');
        if (normalized.equals("..") || normalized.startsWith("../")) {
            throw new IllegalArgumentException("禁止路径穿越: " + rawPath);
        }
        if (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }

        if (forWrite) {
            if (normalized.isEmpty() || ".".equals(normalized)) {
                throw new IllegalArgumentException("写入路径必须指向具体文件: " + rawPath);
            }
            validateWritableTarget(normalized, vueScaffoldLocked);
        }
        return normalized.isEmpty() ? "." : normalized;
    }

    private static void validateWritableTarget(String relativePath, boolean vueScaffoldLocked) {
        String lower = relativePath.toLowerCase(Locale.ROOT);
        if (vueScaffoldLocked && LOCKED_VUE_SCAFFOLD_FILES.contains(lower)) {
            throw new IllegalArgumentException(
                    "禁止修改 Vue 固定骨架基线文件 '" + relativePath + "'，请仅在允许的业务源码文件中修改");
        }
        for (String prefix : FORBIDDEN_DIR_PREFIXES) {
            if (lower.startsWith(prefix) || lower.equals(prefix.substring(0, prefix.length() - 1))) {
                throw new IllegalArgumentException("禁止直接写入受保护只读目录: " + relativePath);
            }
        }
        String fileName = lower.contains("/") ? lower.substring(lower.lastIndexOf('/') + 1) : lower;
        if (".env".equals(fileName) || fileName.startsWith(".env.")) {
            throw new IllegalArgumentException("禁止创建或修改环境变量文件: " + relativePath);
        }
    }

    private static Map<String, Object> safeInput(ToolCallParam param) {
        return param != null && param.getInput() != null ? param.getInput() : Collections.emptyMap();
    }

    private static String getString(Map<String, Object> input, String key) {
        Object val = input.get(key);
        return val != null ? String.valueOf(val) : null;
    }

    private static int getInt(Map<String, Object> input, String key, int defaultValue) {
        Object val = input.get(key);
        if (val instanceof Number num) {
            return num.intValue();
        }
        if (val instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    private static boolean getBoolean(Map<String, Object> input, String key, boolean defaultValue) {
        Object val = input.get(key);
        if (val instanceof Boolean b) {
            return b;
        }
        if (val instanceof String s) {
            return Boolean.parseBoolean(s.trim());
        }
        return defaultValue;
    }

    private static Map<String, Object> prop(String type, String description) {
        Map<String, Object> p = new LinkedHashMap<>(4);
        p.put("type", type);
        p.put("description", description);
        return p;
    }

    private static String uploadEntries(
            AbstractSandboxFilesystem fs,
            RuntimeContext ctx,
            List<Map.Entry<String, byte[]>> entries) {
        List<FileUploadResponse> responses = fs.uploadFiles(ctx, entries);
        List<String> errors = new ArrayList<>();
        if (responses != null) {
            for (FileUploadResponse resp : responses) {
                if (resp != null && !resp.isSuccess()) {
                    errors.add(resp.path() + ": " + resp.error());
                }
            }
        }
        return errors.isEmpty() ? null : "部分文件写入失败: " + String.join("; ", errors);
    }

    static final class WriteFileTool implements AgentTool {

        private final AbstractSandboxFilesystem fs;
        private final ReentrantLock mutationLock;
        private final BooleanSupplier vueScaffoldLockActive;

        WriteFileTool(AbstractSandboxFilesystem fs, ReentrantLock mutationLock, BooleanSupplier vueScaffoldLockActive) {
            this.fs = fs;
            this.mutationLock = mutationLock;
            this.vueScaffoldLockActive = vueScaffoldLockActive;
        }

        @Override
        public String getName() {
            return TOOL_WRITE_FILE;
        }

        @Override
        public String getDescription() {
            return "在 /workspace 中创建或直接覆写单个文件（自动创建父目录，无需先删除）。若需同时写入多个文件请优先使用 write_files。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(4);
            props.put("path", prop("string", "相对于 /workspace 的文件路径，例如 analyze.py 或 src/views/HomeView.vue"));
            props.put("content", prop("string", "完整文件内容（UTF-8）"));

            Map<String, Object> schema = new LinkedHashMap<>(4);
            schema.put("type", "object");
            schema.put("properties", props);
            schema.put("required", List.of("path", "content"));
            return schema;
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                Map<String, Object> input = safeInput(param);
                String rawPath = getString(input, "path");
                String content = getString(input, "content");
                if (content == null) {
                    return ToolResultBlock.error("content 参数不能为空");
                }
                String relativePath;
                try {
                    relativePath = normalizeAndValidatePath(rawPath, true, vueScaffoldLockActive.getAsBoolean());
                } catch (IllegalArgumentException e) {
                    return ToolResultBlock.error(e.getMessage());
                }

                byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
                RuntimeContext ctx = param.getRuntimeContext();
                mutationLock.lock();
                try {
                    String uploadError = uploadEntries(fs, ctx, List.of(Map.entry(relativePath, bytes)));
                    if (uploadError != null) {
                        return ToolResultBlock.error(uploadError);
                    }
                    return ToolResultBlock.text("已写入 " + relativePath + " (" + bytes.length + " bytes)");
                } finally {
                    mutationLock.unlock();
                }
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    static final class WriteFilesTool implements AgentTool {

        private final AbstractSandboxFilesystem fs;
        private final ReentrantLock mutationLock;
        private final BooleanSupplier vueScaffoldLockActive;

        WriteFilesTool(AbstractSandboxFilesystem fs, ReentrantLock mutationLock, BooleanSupplier vueScaffoldLockActive) {
            this.fs = fs;
            this.mutationLock = mutationLock;
            this.vueScaffoldLockActive = vueScaffoldLockActive;
        }

        @Override
        public String getName() {
            return TOOL_WRITE_FILES;
        }

        @Override
        public String getDescription() {
            return "一次调用批量创建或覆写多个 /workspace 文件（最多 20 个，自动创建父目录）。同时写入多个脚本、数据或 Vue 组件文件时优先使用以提速。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> itemProps = new LinkedHashMap<>(4);
            itemProps.put("path", prop("string", "相对于 /workspace 的文件路径"));
            itemProps.put("content", prop("string", "完整文件内容（UTF-8）"));

            Map<String, Object> itemSchema = new LinkedHashMap<>(4);
            itemSchema.put("type", "object");
            itemSchema.put("properties", itemProps);
            itemSchema.put("required", List.of("path", "content"));

            Map<String, Object> filesProp = new LinkedHashMap<>(4);
            filesProp.put("type", "array");
            filesProp.put("description", "待写入的文件列表");
            filesProp.put("items", itemSchema);

            Map<String, Object> props = new LinkedHashMap<>(4);
            props.put("files", filesProp);

            Map<String, Object> schema = new LinkedHashMap<>(4);
            schema.put("type", "object");
            schema.put("properties", props);
            schema.put("required", List.of("files"));
            return schema;
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                Map<String, Object> input = safeInput(param);
                Object rawFiles = input.get("files");
                if (!(rawFiles instanceof List<?> list) || list.isEmpty()) {
                    return ToolResultBlock.error("files 必须是非空数组");
                }
                if (list.size() > MAX_BATCH_WRITE_FILES) {
                    return ToolResultBlock.error("单次批量写入最多支持 " + MAX_BATCH_WRITE_FILES + " 个文件");
                }

                boolean locked = vueScaffoldLockActive.getAsBoolean();
                List<Map.Entry<String, byte[]>> entries = new ArrayList<>(list.size());
                List<String> paths = new ArrayList<>(list.size());
                for (int i = 0; i < list.size(); i++) {
                    Object itemObj = list.get(i);
                    if (!(itemObj instanceof Map<?, ?> itemMap)) {
                        return ToolResultBlock.error("files[" + i + "] 格式无效，须为 {path, content} 对象");
                    }
                    Object pObj = itemMap.get("path");
                    Object cObj = itemMap.get("content");
                    if (pObj == null || cObj == null) {
                        return ToolResultBlock.error("files[" + i + "] 缺少 path 或 content 字段");
                    }
                    String relativePath;
                    try {
                        relativePath = normalizeAndValidatePath(String.valueOf(pObj), true, locked);
                    } catch (IllegalArgumentException e) {
                        return ToolResultBlock.error("files[" + i + "] 路径非法: " + e.getMessage());
                    }
                    entries.add(Map.entry(relativePath, String.valueOf(cObj).getBytes(StandardCharsets.UTF_8)));
                    paths.add(relativePath);
                }

                RuntimeContext ctx = param.getRuntimeContext();
                mutationLock.lock();
                try {
                    String uploadError = uploadEntries(fs, ctx, entries);
                    if (uploadError != null) {
                        return ToolResultBlock.error(uploadError);
                    }
                    StringBuilder summary = new StringBuilder("批量写入成功（共 ")
                            .append(entries.size())
                            .append(" 个文件）：\n");
                    for (int i = 0; i < entries.size(); i++) {
                        summary.append("- ")
                                .append(paths.get(i))
                                .append(" (")
                                .append(entries.get(i).getValue().length)
                                .append(" bytes)\n");
                    }
                    return ToolResultBlock.text(summary.toString().trim());
                } finally {
                    mutationLock.unlock();
                }
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    static final class EditFileTool implements AgentTool {

        private final AbstractSandboxFilesystem fs;
        private final ReentrantLock mutationLock;
        private final BooleanSupplier vueScaffoldLockActive;

        EditFileTool(AbstractSandboxFilesystem fs, ReentrantLock mutationLock, BooleanSupplier vueScaffoldLockActive) {
            this.fs = fs;
            this.mutationLock = mutationLock;
            this.vueScaffoldLockActive = vueScaffoldLockActive;
        }

        @Override
        public String getName() {
            return TOOL_EDIT_FILE;
        }

        @Override
        public String getDescription() {
            return "对已有文件执行精确字符串替换（适合局部微调）；大面积重写请使用 write_file 或 write_files。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(8);
            props.put("path", prop("string", "相对于 /workspace 的文件路径"));
            props.put("old_string", prop("string", "要替换的原文本（须精确匹配）"));
            props.put("new_string", prop("string", "替换后的新文本"));
            props.put("replace_all", prop("boolean", "是否替换全部匹配项，默认 false"));

            Map<String, Object> schema = new LinkedHashMap<>(4);
            schema.put("type", "object");
            schema.put("properties", props);
            schema.put("required", List.of("path", "old_string", "new_string"));
            return schema;
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                Map<String, Object> input = safeInput(param);
                String rawPath = getString(input, "path");
                String oldStr = getString(input, "old_string");
                String newStr = getString(input, "new_string");
                boolean replaceAll = getBoolean(input, "replace_all", false);
                if (oldStr == null || newStr == null) {
                    return ToolResultBlock.error("old_string 与 new_string 不能为空");
                }
                String relativePath;
                try {
                    relativePath = normalizeAndValidatePath(rawPath, true, vueScaffoldLockActive.getAsBoolean());
                } catch (IllegalArgumentException e) {
                    return ToolResultBlock.error(e.getMessage());
                }

                RuntimeContext ctx = param.getRuntimeContext();
                mutationLock.lock();
                try {
                    EditResult result = fs.edit(ctx, relativePath, oldStr, newStr, replaceAll);
                    if (result == null || !result.isSuccess()) {
                        return ToolResultBlock.error(result != null && result.error() != null
                                ? result.error()
                                : "编辑文件失败: " + relativePath);
                    }
                    int count = result.occurrences() != null ? result.occurrences() : 1;
                    return ToolResultBlock.text("已更新 " + relativePath + "（替换 " + count + " 处）");
                } finally {
                    mutationLock.unlock();
                }
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    static final class ReadFileTool implements AgentTool {

        private final AbstractSandboxFilesystem fs;

        ReadFileTool(AbstractSandboxFilesystem fs) {
            this.fs = fs;
        }

        @Override
        public String getName() {
            return TOOL_READ_FILE;
        }

        @Override
        public String getDescription() {
            return "读取 /workspace 中指定文件的文本内容。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(4);
            props.put("path", prop("string", "相对于 /workspace 的文件路径"));
            props.put("offset", prop("integer", "起始行偏移（0 开始，默认 0）"));
            props.put("limit", prop("integer", "读取行数（0 表示全文，默认 0）"));

            Map<String, Object> schema = new LinkedHashMap<>(4);
            schema.put("type", "object");
            schema.put("properties", props);
            schema.put("required", List.of("path"));
            return schema;
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                Map<String, Object> input = safeInput(param);
                String relativePath;
                try {
                    relativePath = normalizeAndValidatePath(getString(input, "path"), false, false);
                } catch (IllegalArgumentException e) {
                    return ToolResultBlock.error(e.getMessage());
                }
                int offset = Math.max(0, getInt(input, "offset", 0));
                int limit = Math.max(0, getInt(input, "limit", 0));
                ReadResult res = fs.read(param.getRuntimeContext(), relativePath, offset, limit);
                if (res == null || !res.isSuccess()) {
                    return ToolResultBlock.error(res != null && res.error() != null
                            ? res.error()
                            : "读取文件失败: " + relativePath);
                }
                FileData data = res.fileData();
                String content = data != null && data.content() != null ? data.content() : "";
                if (content.length() > MAX_READ_CHARS) {
                    content = content.substring(0, MAX_READ_CHARS) + "\n... [已截断，请使用 offset/limit 分段读取]";
                }
                return ToolResultBlock.text(content);
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    static final class ListFilesTool implements AgentTool {

        private final AbstractSandboxFilesystem fs;

        ListFilesTool(AbstractSandboxFilesystem fs) {
            this.fs = fs;
        }

        @Override
        public String getName() {
            return TOOL_LIST_FILES;
        }

        @Override
        public String getDescription() {
            return "列出 /workspace 指定目录下的文件和子目录（默认列出根目录）。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(2);
            props.put("path", prop("string", "相对于 /workspace 的目录路径，默认 '.'"));

            Map<String, Object> schema = new LinkedHashMap<>(4);
            schema.put("type", "object");
            schema.put("properties", props);
            return schema;
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                Map<String, Object> input = safeInput(param);
                String rawPath = getString(input, "path");
                String relativePath = ".";
                if (rawPath != null && !rawPath.isBlank()) {
                    try {
                        relativePath = normalizeAndValidatePath(rawPath, false, false);
                    } catch (IllegalArgumentException e) {
                        return ToolResultBlock.error(e.getMessage());
                    }
                }
                LsResult res = fs.ls(param.getRuntimeContext(), relativePath);
                if (res == null || !res.isSuccess()) {
                    return ToolResultBlock.error(res != null && res.error() != null
                            ? res.error()
                            : "列目录失败: " + relativePath);
                }
                List<FileInfo> entries = res.entries();
                if (entries == null || entries.isEmpty()) {
                    return ToolResultBlock.text("(empty)");
                }
                StringBuilder sb = new StringBuilder();
                int count = 0;
                for (FileInfo info : entries) {
                    if (count >= MAX_LIST_ENTRIES) {
                        sb.append("... (共 ").append(entries.size()).append(" 项，已截断)\n");
                        break;
                    }
                    sb.append(info.isDirectory() ? "[DIR]  " : "[FILE] ")
                            .append(info.path())
                            .append('\n');
                    count++;
                }
                return ToolResultBlock.text(sb.toString().trim());
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    static final class GrepFilesTool implements AgentTool {

        private final AbstractSandboxFilesystem fs;

        GrepFilesTool(AbstractSandboxFilesystem fs) {
            this.fs = fs;
        }

        @Override
        public String getName() {
            return TOOL_GREP_FILES;
        }

        @Override
        public String getDescription() {
            return "在 /workspace 中按关键字或正则检索匹配行。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(4);
            props.put("pattern", prop("string", "搜索文本或正则"));
            props.put("path", prop("string", "搜索目录，默认 '.'"));
            props.put("glob", prop("string", "可选文件名通配符，例如 '*.vue' 或 '*.py'"));

            Map<String, Object> schema = new LinkedHashMap<>(4);
            schema.put("type", "object");
            schema.put("properties", props);
            schema.put("required", List.of("pattern"));
            return schema;
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> {
                Map<String, Object> input = safeInput(param);
                String pattern = getString(input, "pattern");
                if (pattern == null || pattern.isBlank()) {
                    return ToolResultBlock.error("pattern 不能为空");
                }
                String rawPath = getString(input, "path");
                String relativePath = ".";
                if (rawPath != null && !rawPath.isBlank()) {
                    try {
                        relativePath = normalizeAndValidatePath(rawPath, false, false);
                    } catch (IllegalArgumentException e) {
                        return ToolResultBlock.error(e.getMessage());
                    }
                }
                String glob = getString(input, "glob");
                GrepResult res = fs.grep(param.getRuntimeContext(), pattern, relativePath, glob);
                if (res == null || !res.isSuccess()) {
                    return ToolResultBlock.error(res != null && res.error() != null
                            ? res.error()
                            : "搜索失败");
                }
                List<GrepMatch> matches = res.matches();
                if (matches == null || matches.isEmpty()) {
                    return ToolResultBlock.text("未找到匹配项");
                }
                StringBuilder sb = new StringBuilder();
                int limit = Math.min(matches.size(), MAX_GREP_MATCHES);
                for (int i = 0; i < limit; i++) {
                    GrepMatch m = matches.get(i);
                    sb.append(m.path()).append(':').append(m.line()).append(": ").append(m.text()).append('\n');
                }
                if (matches.size() > MAX_GREP_MATCHES) {
                    sb.append("... (共 ").append(matches.size()).append(" 条，已截断)");
                }
                return ToolResultBlock.text(sb.toString().trim());
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }
}
