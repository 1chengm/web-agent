package com.mcc.webagent.config;

import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.util.JsonUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 桥接全局 {@link JsonUtils#mapper()} 至 MyBatis-Plus {@link JacksonTypeHandler}
 * 并注册唯一 Jackson 2 {@link ObjectMapper} Bean（避免干扰 Spring Boot 4 原生 Jackson 3 {@code JsonMapper}）。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Configuration
public class Jackson2Config {

    @Bean("jackson2ObjectMapper")
    public ObjectMapper jackson2ObjectMapper() {
        ObjectMapper mapper = JsonUtils.mapper();
        JacksonTypeHandler.setObjectMapper(mapper);
        return mapper;
    }
}
