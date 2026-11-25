package com.mcc.webagent.common.enums;

/**
 * 产物生命周期状态枚举，同时维护数据库大写编码与 SSE 画布小写编码。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum ArtifactStatusEnum {

    /**
     * 产物正在生成或构建中。
     */
    GENERATING("GENERATING", "generating"),

    /**
     * 产物已生成就绪，可用于预览或下载。
     */
    READY("READY", "ready"),

    /**
     * 产物生成或校验失败。
     */
    FAILED("FAILED", "failed");

    private final String dbCode;
    private final String streamCode;

    ArtifactStatusEnum(String dbCode, String streamCode) {
        this.dbCode = dbCode;
        this.streamCode = streamCode;
    }

    public String getDbCode() {
        return dbCode;
    }

    public String getStreamCode() {
        return streamCode;
    }

    /**
     * 判断当前状态是否为终态。
     */
    public boolean isTerminal() {
        return this == READY || this == FAILED;
    }
}
