package com.mcc.webagent.common.enums;

/**
 * 沙箱运行配置枚举，用于派生不同场景下的隔离会话标识。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum SandboxProfileEnum {

    /**
     * Vue Web 应用 Docker 构建沙箱配置（会话键格式：{@code webapp:site-{siteId}}）。
     */
    WEB_APP("webapp:site-"),

    /**
     * M4 预留 PPT 沙箱配置（会话键格式：{@code ppt:conv-{convId}}）。
     */
    PPT("ppt:conv-");

    private final String sessionPrefix;

    SandboxProfileEnum(String sessionPrefix) {
        this.sessionPrefix = sessionPrefix;
    }

    public String getSessionPrefix() {
        return sessionPrefix;
    }

    /**
     * 根据站点或会话主键派生显式隔离的沙箱会话 ID。
     *
     * @param resourceId 资源主键（WEB_APP 传 siteId，PPT 传 conversationId）
     * @return 派生后的沙箱隔离 sessionId
     */
    public String deriveSessionId(long resourceId) {
        return sessionPrefix + resourceId;
    }
}
