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
     * 校验当前引擎生效前的必填配置（无必填项的引擎可保持空实现）。
     */
    default void validateConfig() {
    }

    /**
     * 构建当前引擎对应的 {@link SandboxFilesystemSpec}（公共的隔离级别、投影与快照策略由 {@link SandboxProviderExecutor} 统一装配）。
     */
    SandboxFilesystemSpec createSpec();
}
