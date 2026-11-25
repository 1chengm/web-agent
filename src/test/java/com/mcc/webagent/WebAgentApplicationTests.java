package com.mcc.webagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.SharedUserMemoryStore;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.site.ObjectStoragePort;
import io.agentscope.harness.agent.DistributedStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class WebAgentApplicationTests {

    @Autowired
    private WebAgentProperties properties;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    @Qualifier("jackson2ObjectMapper")
    private ObjectMapper jackson2ObjectMapper;

    @Autowired
    private JsonMapper jackson3JsonMapper;

    @Autowired(required = false)
    private DistributedStore distributedStore;

    @Autowired(required = false)
    private SharedUserMemoryStore sharedUserMemoryStore;

    @Autowired(required = false)
    private ObjectStoragePort objectStoragePort;

    @Test
    void contextLoads() {
        assertThat(properties.getModels().getSlots()).containsKeys("chat", "builder", "memory");
        WebAgentProperties.ModelSlot chatSlot = properties.getModels().getSlots().get("chat");
        assertThat(chatSlot.getProvider()).isNotBlank();
        assertThat(chatSlot.getModel()).isNotBlank();
        assertThat(chatSlot.getBaseUrl()).isNotNull();
        assertThat(chatSlot.getApiKey()).isNotNull();
        assertThat(passwordEncoder.matches("secret", passwordEncoder.encode("secret"))).isTrue();
        assertThat(jackson2ObjectMapper).isNotNull();
        assertThat(jackson3JsonMapper).isNotNull();
        assertThat(distributedStore).isNull();
        assertThat(sharedUserMemoryStore).isNull();
        assertThat(objectStoragePort).isNull();
    }
}
