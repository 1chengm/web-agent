package com.mcc.webagent.agent.builder;

import com.mcc.webagent.agent.sandbox.StdinDockerSandbox;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.filesystem.model.EditResult;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileData;
import io.agentscope.harness.agent.filesystem.model.FileInfo;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import io.agentscope.harness.agent.filesystem.model.GrepMatch;
import io.agentscope.harness.agent.filesystem.model.GrepResult;
import io.agentscope.harness.agent.filesystem.model.LsResult;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import io.agentscope.harness.agent.filesystem.sandbox.PinnedSandboxFilesystem;
import io.agentscope.harness.agent.filesystem.sandbox.SandboxBackedFilesystem;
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

/**
 * 构建器（Runtime B）专用沙箱文件工具集，配合 {@code HarnessAgent.Builder.disableFilesystemTools()} 替换框架默认文件工具。
 * <p>
 * 相比框架内置 {@code FilesystemTool}，本工具集针对「基于固定 Vue 3 骨架模板生成网页应用」场景做了三项核心增强：
 * <ol>
 *   <li>{@code write_file} 支持直接创建或覆写已有文件（绕过框架禁止覆写限制，直接走二进制流落盘）；</li>
 *   <li>新增 {@code write_files} 支持单次工具调用批量创建/覆写多个文件，大幅减少大模型多轮往返耗时；</li>
 *   <li>工具层内置骨架只读基线保护（禁止篡改 {@code vite.config.ts}、{@code src/main.ts}、{@code .env*} 等）与路径防穿越校验。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-11-25
 */
public final class BuilderFilesystemTools {

    /**
     * 工具名称常量定义。
     */
    public static final String TOOL_WRITE_FILE = "write_file";
    public static final String TOOL_WRITE_FILES = "write_files";
    public static final String TOOL_EDIT_FILE = "edit_file";
    public static final String TOOL_READ_FILE = "read_file";
    public static final String TOOL_LIST_FILES = "list_files";
    public static final String TOOL_GREP_FILES = "grep_files";

    /**
     * 单次批量写入允许的最大文件数。
     */
    private static final int MAX_BATCH_WRITE_FILES = 20;

    /**
     * 单次读取文件返回的最大字符数上限。
     */
    private static final int MAX_READ_CHARS = 40_000;

    /**
     * 目录枚举与检索结果最大条目数。
     */
    private static final int MAX_LIST_ENTRIES = 200;
    private static final int MAX_GREP_MATCHES = 100;

    /**
     * 固定 Vue 骨架中禁止模型修改的基线文件集合（工具层硬保护）。
     */
    private static final Set<String> LOCKED_SCAFFOLD_FILES = Set.of(
            "vite.config.ts",
            "vite-plugin-wa-source-tagger.ts",
            "tsconfig.json",
            "tailwind.config.js",
            "postcss.config.js",
            "src/main.ts",
            "pnpm-lock.yaml");

    /**
     * 禁止写入的目录前缀集合。
     */
    private static final Set<String> FORBIDDEN_DIR_PREFIXES = Set.of(
            "node_modules/",
            "dist/",
            ".git/");

    /**
     * 随文件写改一并触发 {@code pnpm run build} 时的默认超时时间（秒）。
     */
    private static final int INLINE_BUILD_TIMEOUT_SECONDS = 120;

    private static final String WORKSPACE_PREFIX = "/workspace/";

    private BuilderFilesystemTools() {
    }

    /**
     * 装配构建器专用文件工具集（保留框架自动注册的 {@code execute} Shell 工具）。
     *
     * @param fs 绑定的沙箱文件系统
     * @return 已注册全部文件工具的 {@link Toolkit}
     */
    public static Toolkit createToolkit(AbstractSandboxFilesystem fs) {
        Objects.requireNonNull(fs, "fs must not be null");
        // 同一沙箱实例共享一把公平互斥锁：大模型常在同一轮并发发起多个针对同一文件的 edit_file / write_file，
        // 串行化写改与内联构建可彻底杜绝读-改-写竞态导致的部分修改丢失（Lost Update）。
        ReentrantLock mutationLock = new ReentrantLock(true);
        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(new WriteFileTool(fs, mutationLock));
        toolkit.registerAgentTool(new WriteFilesTool(fs, mutationLock));
        toolkit.registerAgentTool(new EditFileTool(fs, mutationLock));
        toolkit.registerAgentTool(new ReadFileTool(fs));
        toolkit.registerAgentTool(new ListFilesTool(fs));
        toolkit.registerAgentTool(new GrepFilesTool(fs));
        return toolkit;
    }

    /**
     * 规范化工作区内的目标路径，拦截路径穿越、绝对越界及写入只读基线文件。
     *
     * @param rawPath    工具入参路径
     * @param forWrite   是否为写/改操作（写操作额外拦截锁定骨架文件与敏感文件）
     * @return 规范化后的工作区相对路径（例如 {@code src/views/HomeView.vue}）
     */
    static String normalizeAndValidatePath(String rawPath, boolean forWrite) {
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
            validateWritableTarget(normalized);
        }
        return normalized.isEmpty() ? "." : normalized;
    }

    private static void validateWritableTarget(String relativePath) {
        String lower = relativePath.toLowerCase(Locale.ROOT);
        if (LOCKED_SCAFFOLD_FILES.contains(lower)) {
            throw new IllegalArgumentException(
                    "禁止修改固定骨架基线文件 '" + relativePath + "'，请仅在允许的业务源码文件中修改");
        }
        for (String prefix : FORBIDDEN_DIR_PREFIXES) {
            if (lower.startsWith(prefix) || lower.equals(prefix.substring(0, prefix.length() - 1))) {
                throw new IllegalArgumentException("禁止直接写入受保护目录: " + relativePath);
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

    /**
     * 统一文件落盘入口（供单文件 {@code write_file} 与多文件 {@code write_files} 共用）：
     * 当底层文件系统绑定 {@link StdinDockerSandbox} 时，直接走单次内存 POSIX tar 管道
     * {@link StdinDockerSandbox#uploadFilesBatch}；其余场景回退标准 {@code fs.uploadFiles}。
     *
     * @return 写入成功返回 {@code null}，失败返回可读错误说明
     */
    private static String uploadEntries(
            AbstractSandboxFilesystem fs,
            RuntimeContext ctx,
            List<Map.Entry<String, byte[]>> entries) {
        if (fs instanceof SandboxBackedFilesystem sbf
                && sbf.getSandbox() instanceof StdinDockerSandbox stdinSandbox) {
            if (fs instanceof PinnedSandboxFilesystem pinnedFs && !pinnedFs.isSandboxRunning()) {
                return "文件写入失败: Sandbox has been released";
            }
            try {
                stdinSandbox.uploadFilesBatch(entries);
                return null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "文件写入被中断: " + e.getMessage();
            } catch (Exception e) {
                return "文件写入失败: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
        }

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

    /**
     * 可选在文件写入/编辑后立即在同一轮内联执行 {@code pnpm run build}，省去模型额外一次往返推理。
     */
    private static String appendInlineBuildResult(
            AbstractSandboxFilesystem fs,
            RuntimeContext ctx,
            String baseText,
            boolean runBuild) {
        if (!runBuild) {
            return baseText;
        }
        ExecuteResponse resp = fs.execute(
                ctx,
                "cd /workspace && pnpm run build && test -f /workspace/dist/index.html",
                INLINE_BUILD_TIMEOUT_SECONDS);
        if (resp != null && resp.isSuccess()) {
            String out = resp.output() != null ? resp.output().trim() : "";
            return baseText + "\n\n[pnpm run build 成功 (exit=0)，已生成 /workspace/dist/index.html]\n" + out;
        }
        int code = resp != null && resp.exitCode() != null ? resp.exitCode() : -1;
        String out = resp != null && resp.output() != null ? resp.output().trim() : "null response";
        return baseText + "\n\n[pnpm run build 失败 (exit=" + code + ")，请根据以下报错修复]\n" + out;
    }

    /**
     * 创建或直接覆写单个工作区文件。
     */
    static final class WriteFileTool implements AgentTool {

        private final AbstractSandboxFilesystem fs;
        private final ReentrantLock mutationLock;

        WriteFileTool(AbstractSandboxFilesystem fs, ReentrantLock mutationLock) {
            this.fs = fs;
            this.mutationLock = mutationLock;
        }

        @Override
        public String getName() {
            return TOOL_WRITE_FILE;
        }

        @Override
        public String getDescription() {
            return "在 /workspace 中创建或直接覆写指定文件（自动创建父目录，无需先删除）。适用于单个源码文件的新建或整文件更新；若需同时写入多个文件请优先使用 write_files。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(4);
            props.put("path", prop("string", "相对于 /workspace 的文件路径，例如 src/views/HomeView.vue"));
            props.put("content", prop("string", "完整文件内容（UTF-8）"));
            props.put("run_build", prop("boolean", "写入完成后是否立即执行 pnpm run build 验证（默认 false）"));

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
                boolean runBuild = getBoolean(input, "run_build", false);
                if (content == null) {
                    return ToolResultBlock.error("content 参数不能为空");
                }
                String relativePath;
                try {
                    relativePath = normalizeAndValidatePath(rawPath, true);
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
                    String msg = "已写入 " + relativePath + " (" + bytes.length + " bytes)";
                    return ToolResultBlock.text(appendInlineBuildResult(fs, ctx, msg, runBuild));
                } finally {
                    mutationLock.unlock();
                }
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    /**
     * 单次调用批量创建或覆写多个工作区文件，大幅减少多轮交互往返。
     */
    static final class WriteFilesTool implements AgentTool {

        private final AbstractSandboxFilesystem fs;
        private final ReentrantLock mutationLock;

        WriteFilesTool(AbstractSandboxFilesystem fs, ReentrantLock mutationLock) {
            this.fs = fs;
            this.mutationLock = mutationLock;
        }

        @Override
        public String getName() {
            return TOOL_WRITE_FILES;
        }

        @Override
        public String getDescription() {
            return "一次调用批量创建或覆写多个 /workspace 文件（最多 20 个，自动创建父目录）。首次构建应用或同步改动多个组件/数据/样式文件时优先使用此工具以显著提速。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> itemProps = new LinkedHashMap<>(4);
            itemProps.put("path", prop("string", "相对于 /workspace 的文件路径，例如 src/data/portfolio.ts"));
            itemProps.put("content", prop("string", "该文件的完整内容（UTF-8）"));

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
            props.put("run_build", prop("boolean", "全部文件写入完成后是否立即执行 pnpm run build（推荐传 true，一步完成写码+构建）"));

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
                boolean runBuild = getBoolean(input, "run_build", false);
                Object rawFiles = input.get("files");
                if (!(rawFiles instanceof List<?> list) || list.isEmpty()) {
                    return ToolResultBlock.error("files 必须是非空数组");
                }
                if (list.size() > MAX_BATCH_WRITE_FILES) {
                    return ToolResultBlock.error("单次批量写入最多支持 " + MAX_BATCH_WRITE_FILES + " 个文件");
                }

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
                        relativePath = normalizeAndValidatePath(String.valueOf(pObj), true);
                    } catch (IllegalArgumentException e) {
                        return ToolResultBlock.error("files[" + i + "] 路径非法: " + e.getMessage());
                    }
                    byte[] bytes = String.valueOf(cObj).getBytes(StandardCharsets.UTF_8);
                    entries.add(Map.entry(relativePath, bytes));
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
                    return ToolResultBlock.text(
                            appendInlineBuildResult(fs, ctx, summary.toString().trim(), runBuild));
                } finally {
                    mutationLock.unlock();
                }
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    /**
     * 精确字符串替换工具（依赖 StdinDockerSandbox 修复后的原生 edit 通道）。
     */
    static final class EditFileTool implements AgentTool {

        private final AbstractSandboxFilesystem fs;
        private final ReentrantLock mutationLock;

        EditFileTool(AbstractSandboxFilesystem fs, ReentrantLock mutationLock) {
            this.fs = fs;
            this.mutationLock = mutationLock;
        }

        @Override
        public String getName() {
            return TOOL_EDIT_FILE;
        }

        @Override
        public String getDescription() {
            return "对已有文件执行精确字符串替换（适合局部微调）；若需大面积重写请直接使用 write_file 或 write_files。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(8);
            props.put("path", prop("string", "相对于 /workspace 的文件路径"));
            props.put("old_string", prop("string", "要替换的原文本（须精确匹配）"));
            props.put("new_string", prop("string", "替换后的新文本"));
            props.put("replace_all", prop("boolean", "是否替换全部匹配项，默认 false"));
            props.put("run_build", prop("boolean", "替换完成后是否立即执行 pnpm run build 验证（默认 false）"));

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
                boolean runBuild = getBoolean(input, "run_build", false);
                if (oldStr == null || newStr == null) {
                    return ToolResultBlock.error("old_string 与 new_string 不能为空");
                }
                String relativePath;
                try {
                    relativePath = normalizeAndValidatePath(rawPath, true);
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
                    String msg = "已更新 " + relativePath + "（替换 " + count + " 处）";
                    return ToolResultBlock.text(appendInlineBuildResult(fs, ctx, msg, runBuild));
                } finally {
                    mutationLock.unlock();
                }
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    /**
     * 读取文件内容工具。
     */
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
                    relativePath = normalizeAndValidatePath(getString(input, "path"), false);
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

    /**
     * 列出目录内容工具。
     */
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
                        relativePath = normalizeAndValidatePath(rawPath, false);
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

    /**
     * 文本搜索工具。
     */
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
            return "在 /workspace 源码中按关键字检索匹配行。";
        }

        @Override
        public Map<String, Object> getParameters() {
            Map<String, Object> props = new LinkedHashMap<>(4);
            props.put("pattern", prop("string", "搜索文本或正则"));
            props.put("path", prop("string", "搜索目录，默认 'src'"));
            props.put("glob", prop("string", "可选文件名通配符，例如 '*.vue'"));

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
                String relativePath = "src";
                if (rawPath != null && !rawPath.isBlank()) {
                    try {
                        relativePath = normalizeAndValidatePath(rawPath, false);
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
