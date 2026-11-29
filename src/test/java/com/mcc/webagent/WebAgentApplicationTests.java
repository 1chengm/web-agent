package com.mcc.webagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.AuthTokenInterceptor;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.mapper.DeployVersionMapper;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.mapper.SiteMapper;
import com.mcc.webagent.mapper.SysUserMapper;
import com.mcc.webagent.mapper.ToolCallLogMapper;
import com.mcc.webagent.service.UserService;
import io.agentscope.harness.agent.DistributedStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class WebAgentApplicationTests {

    @MockitoBean
    private SysUserMapper sysUserMapper;

    @MockitoBean
    private ChatConversationMapper chatConversationMapper;

    @MockitoBean
    private ChatMessageMapper chatMessageMapper;

    @MockitoBean
    private ChatTurnMapper chatTurnMapper;

    @MockitoBean
    private ToolCallLogMapper toolCallLogMapper;

    @MockitoBean
    private SiteMapper siteMapper;

    @MockitoBean
    private ArtifactMapper artifactMapper;

    @MockitoBean
    private DeployVersionMapper deployVersionMapper;

    @MockitoBean
    private PptDeckMapper pptDeckMapper;

    @Autowired
    private WebAgentProperties properties;

    @Autowired
    private JwtUtils jwtUtils;

    @Autowired
    private AuthTokenInterceptor authTokenInterceptor;

    @Autowired
    private UserService userService;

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
    private ObjectStorageManager objectStorageManager;

    @Test
    void contextLoads() {
        assertThat(properties.getModels().getSlots()).containsKeys("chat", "builder", "memory", "ppt");
        WebAgentProperties.ModelSlot chatSlot = properties.getModels().getSlots().get("chat");
        assertThat(chatSlot.getProvider()).isNotBlank();
        assertThat(chatSlot.getModel()).isNotBlank();
        assertThat(chatSlot.getBaseUrl()).isNotNull();
        assertThat(chatSlot.getApiKey()).isNotNull();
        assertThat(jwtUtils).isNotNull();
        assertThat(authTokenInterceptor).isNotNull();
        assertThat(userService).isNotNull();
        assertThat(jackson2ObjectMapper).isNotNull();
        assertThat(jackson3JsonMapper).isNotNull();
        assertThat(distributedStore).isNull();
        assertThat(sharedUserMemoryStore).isNull();
        assertThat(objectStorageManager).isNull();
    }
}
