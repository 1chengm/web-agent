package com.mcc.webagent.common.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 工具输出解析纯静态工具：统一收口 {@code execute} 工具首行退出码识别逻辑，
 * 供 {@code TaskCircuitBreakerMiddleware} 与 {@code ToolCallTracker} 共享，避免正则重复定义及非命令工具误提取。
 *
 * @author web-agent
 * @since 2026-12-23
 */
public final class ToolOutputParser {

    public static final String EXECUTE_TOOL_NAME = "execute";

    private static final Pattern EXIT_CODE_PATTERN =
            Pattern.compile("^Exit code:\\s*(-?\\d+)", Pattern.CASE_INSENSITIVE);

    private ToolOutputParser() {
    }

    /**
     * 仅针对 {@code execute} 工具解析输出首行的 {@code Exit code: <n>}；非 {@code execute} 工具或未匹配返回 {@code null}。
     */
    public static Integer extractExecuteExitCode(String toolName, String output) {
        if (!EXECUTE_TOOL_NAME.equalsIgnoreCase(toolName) || output == null || output.isBlank()) {
            return null;
        }
        Matcher matcher = EXIT_CODE_PATTERN.matcher(output.trim());
        if (!matcher.find()) {
            return null;
        }
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
