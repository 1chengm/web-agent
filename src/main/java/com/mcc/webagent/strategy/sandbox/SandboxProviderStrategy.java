package com.mcc.webagent.strategy.sandbox;

import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;

/**
 * 沙箱执行引擎策略接口（对齐 {@code strategy/mail/} 规范，支持 {@code docker}、{@code agentrun} 及后续 {@code e2b} / {@code opensandbox} 零侵入扩展）。
 *
 * @author web-agent
 * @since 2026-12-22
 */
public interface SandboxProviderStrategy {

    /**
     * 引擎标识（小写，如 {@code docker} / {@code agentrun}）。
     */
    String provider();

    /**
     * 该引擎的默认全局最大并发沙箱数（可由 {@code webagent.sandbox.max-concurrent.<provider>} 覆盖）。
     */
    int defaultMaxConcurrent();

    /**
     * 构建并校验当前引擎对应的 {@link SandboxFilesystemSpec}（隔离级别与分布式快照守卫由 {@link SandboxProviderExecutor} 统一装配）。
     */
    SandboxFilesystemSpec createSpec();

    /**
     * 返回当前沙箱引擎的精简客观环境能力说明，由 {@code TaskModeHandler} 动态拼入系统提示词（零引擎分支硬编码）。
     */
    default String environmentGuide() {
        return "";
    }
}
