package com.mcc.webagent.agent.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Map;

/**
 * 标准 SSE 事件帧载荷定义集合。
 *
 * @author mcc
 * @since 2026-12-01
 */
public final class SseFramePayloads {

    private SseFramePayloads() {
    }

    @Getter
    @AllArgsConstructor
    public static final class TurnStart {
        private final Long turnId;
        private final Long conversationId;
        private final String mode;
    }

    @Getter
    @AllArgsConstructor
    public static final class TurnEnd {
        private final Long messageId;
        private final String finishReason;
    }

    @Getter
    @AllArgsConstructor
    public static final class TextFrame {
        private final String source;
        private final String text;
    }

    @Getter
    @AllArgsConstructor
    public static final class ToolStart {
        private final String source;
        private final String callId;
        private final String name;
        private final Map<String, Object> args;
    }

    @Getter
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static final class ToolResult {
        private final String source;
        private final String callId;
        private final String status;
        private final String summary;
        private final String tail;
        private final Integer exitCode;
        private final long costMs;
    }

    @Getter
    @AllArgsConstructor
    public static final class ArtifactUpdate {
        private final Long artifactId;
        private final String kind;
        private final String status;
        private final String title;
        private final Integer version;
        private final String previewUrl;
        private final String downloadUrl;
        private final Map<String, Object> meta;
    }
}
