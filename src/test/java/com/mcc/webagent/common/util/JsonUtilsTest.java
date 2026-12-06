package com.mcc.webagent.common.util;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link JsonUtils} 单元测试：验证全局不可变配置（忽略未知字段、ISO-8601 时间格式）、
 * 常用读写方法与异常安全兜底。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class JsonUtilsTest {

    record SamplePayload(String name, OffsetDateTime createdAt) {
    }

    @Test
    void serializesJavaTimeAsIsoAndIgnoresUnknownProperties() {
        OffsetDateTime ts = OffsetDateTime.of(2026, 12, 6, 14, 0, 0, 0, ZoneOffset.ofHours(8));
        String json = JsonUtils.toJson(new SamplePayload("epsilon", ts));
        assertTrue(json.contains("\"name\":\"epsilon\""));
        assertTrue(json.contains("2026-12-06T14:00:00"));

        String jsonWithExtra = "{\"name\":\"epsilon\",\"unknownField\":123}";
        SamplePayload parsed = JsonUtils.fromJson(jsonWithExtra, SamplePayload.class);
        assertEquals("epsilon", parsed.name());

        Map<String, Object> map = JsonUtils.fromJson(jsonWithExtra, new TypeReference<>() {});
        assertEquals(123, map.get("unknownField"));

        JsonNode tree = JsonUtils.readTree(jsonWithExtra);
        assertEquals("epsilon", tree.path("name").asText());

        assertThrows(IllegalStateException.class, () -> JsonUtils.readTree("{broken-json"));
        assertEquals("{}", JsonUtils.toJsonOrFallback(new Object() {
            @SuppressWarnings("unused")
            public String getBroken() {
                throw new RuntimeException("boom");
            }
        }, "{}"));
    }
}
