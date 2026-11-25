package com.mcc.webagent.config;

import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Configures an isolated Jackson 2 {@link ObjectMapper} for MyBatis-Plus {@link JacksonTypeHandler}
 * and internal AgentScope / JJWT callers without interfering with Spring Boot 4's Jackson 3 {@code JsonMapper}.
 */
@Configuration
public class Jackson2Config {

    @Bean("jackson2ObjectMapper")
    public ObjectMapper jackson2ObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.findAndRegisterModules();
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        JacksonTypeHandler.setObjectMapper(mapper);
        return mapper;
    }
}
