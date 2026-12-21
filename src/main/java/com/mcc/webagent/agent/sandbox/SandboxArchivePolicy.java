package com.mcc.webagent.agent.sandbox;

import java.util.List;

/**
 * 沙箱工作区快照与源码打包公共策略（Docker 与 AgentRun 共用，消除实现类间反向依赖）。
 *
 * @author web-agent
 * @since 2026-12-22
 */
public final class SandboxArchivePolicy {

    /** 工作区快照归档体积硬上限（16MB），防止依赖目录或大文件撑爆 JVM 与 PostgreSQL。 */
    public static final int MAX_SNAPSHOT_BYTES = 16 * 1024 * 1024;

    /** 快照与源码打包统一排除目录（同时包含带 {@code ./} 前缀与裸名，兼容不同 tar 匹配规则）。 */
    public static final List<String> SNAPSHOT_EXCLUDES = List.of(
            "./node_modules", "node_modules",
            "./dist", "dist",
            "./.git", ".git",
            "./.pnpm-store", ".pnpm-store",
            "./.vite", ".vite",
            "./.skills-cache", ".skills-cache",
            "./__pycache__", "__pycache__",
            "./.venv", ".venv",
            "./uploads", "uploads");

    private SandboxArchivePolicy() {
    }

    /**
     * 拼装 {@code tar --exclude=...} 参数串；{@code excludeEnv=true} 时额外剔除 {@code .env*} 敏感文件。
     */
    public static String buildTarExcludeFlags(boolean excludeEnv) {
        StringBuilder sb = new StringBuilder(256);
        for (String pattern : SNAPSHOT_EXCLUDES) {
            sb.append(" --exclude=").append(shellSingleQuote(pattern));
        }
        if (excludeEnv) {
            sb.append(" --exclude='./.env' --exclude='.env' --exclude='./.env.*' --exclude='.env.*'");
        }
        return sb.toString();
    }

    /**
     * POSIX Shell 单引号安全转义。
     */
    public static String shellSingleQuote(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
