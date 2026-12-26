package com.mcc.webagent.common.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;

/**
 * 全局统一 JSON 序列化/反序列化静态工具（基于 Jackson 2 {@link ObjectMapper}）：
 * <ul>
 *   <li>与 {@link com.mcc.webagent.config.Jackson2Config} 及 MyBatis-Plus {@code JacksonTypeHandler} 共用同一不可变配置实例；</li>
 *   <li>消除全项目重复的 {@code @Qualifier("jackson2ObjectMapper")} 注入与受检异常样板代码。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-06
 */
public final class JsonUtils {

    private static final ObjectMapper MAPPER = buildMapper();

    private JsonUtils() {
    }

    private static ObjectMapper buildMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.findAndRegisterModules();
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        return mapper;
    }

    /**
     * 获取全局共享的 Jackson 2 {@link ObjectMapper}（仅供框架桥接，禁止在业务侧修改其配置）。
     */
    public static ObjectMapper mapper() {
        return MAPPER;
    }

    public static String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败: " + e.getMessage(), e);
        }
    }

    public static String toPrettyJson(Object value) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 格式化序列化失败: " + e.getMessage(), e);
        }
    }

    public static String toJsonOrFallback(Object value, String fallback) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return fallback;
        }
    }

    public static <T> T fromJson(String json, Class<T> targetType) {
        try {
            return MAPPER.readValue(json, targetType);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 反序列化失败: " + e.getMessage(), e);
        }
    }

    public static <T> T fromJson(String json, TypeReference<T> typeRef) {
        try {
            return MAPPER.readValue(json, typeRef);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 反序列化失败: " + e.getMessage(), e);
        }
    }

    public static <T> T fromJson(InputStream in, Class<T> targetType) {
        try {
            return MAPPER.readValue(in, targetType);
        } catch (IOException e) {
            throw new IllegalStateException("从输入流解析 JSON 失败: " + e.getMessage(), e);
        }
    }

    public static <T> T fromJson(InputStream in, TypeReference<T> typeRef) {
        try {
            return MAPPER.readValue(in, typeRef);
        } catch (IOException e) {
            throw new IllegalStateException("从输入流解析 JSON 失败: " + e.getMessage(), e);
        }
    }

    public static JsonNode readTree(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 树解析失败: " + e.getMessage(), e);
        }
    }

    /**
     * 容错解析 JSON 为 {@link JsonNode}；空串或非法 JSON 返回 {@code null}。
     */
    public static JsonNode readTreeOrNull(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    /**
     * 解析流式传输中可能尚未闭合的扁平 JSON 对象，无法补全时返回 {@code null}。
     */
    public static JsonNode readPartialObject(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        JsonNode direct = readTreeOrNull(raw);
        if (direct != null && direct.isObject()) {
            return direct;
        }
        String trimmed = trimTrailingIncompleteEscape(raw);
        for (String suffix : new String[]{"\"}", "}"}) {
            JsonNode repaired = readTreeOrNull(trimmed + suffix);
            if (repaired != null && repaired.isObject()) {
                return repaired;
            }
        }
        return null;
    }

    private static String trimTrailingIncompleteEscape(String raw) {
        int end = raw.length();
        int uIdx = raw.lastIndexOf("\\u");
        if (uIdx >= 0 && end - uIdx < 6 && isEvenBackslashPrefix(raw, uIdx)) {
            end = uIdx;
        }
        int slashes = 0;
        for (int i = end - 1; i >= 0 && raw.charAt(i) == '\\'; i--) {
            slashes++;
        }
        if ((slashes & 1) == 1) {
            end--;
        }
        return raw.substring(0, end);
    }

    private static boolean isEvenBackslashPrefix(String s, int slashIdx) {
        int count = 0;
        for (int i = slashIdx - 1; i >= 0 && s.charAt(i) == '\\'; i--) {
            count++;
        }
        return (count & 1) == 0;
    }

    public static <T> T convertValue(Object fromValue, Class<T> targetType) {
        return MAPPER.convertValue(fromValue, targetType);
    }

    public static <T> T convertValue(Object fromValue, TypeReference<T> typeRef) {
        return MAPPER.convertValue(fromValue, typeRef);
    }

    public static ObjectNode createObjectNode() {
        return MAPPER.createObjectNode();
    }

    public static ArrayNode createArrayNode() {
        return MAPPER.createArrayNode();
    }
}
