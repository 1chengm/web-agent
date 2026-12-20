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
     * 容错解析 JSON 为 {@link JsonNode}；空串或非法 JSON 返回 {@code null}，避免调用方重复判空与 try/catch。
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
