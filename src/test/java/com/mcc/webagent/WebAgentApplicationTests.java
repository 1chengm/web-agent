package com.mcc.webagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.cache.CacheService;
import com.mcc.webagent.channel.router.ChannelRouter;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.AuthTokenInterceptor;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.manager.UnavailableObjectStorageManager;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.ChannelConversationBindingMapper;
import com.mcc.webagent.mapper.ChannelTaskEventMapper;
import com.mcc.webagent.mapper.ChannelTaskMapper;
import com.mcc.webagent.mapper.ChannelUserIdentityMapper;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.mapper.DeployVersionMapper;
import com.mcc.webagent.mapper.PermissionMapper;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.mapper.RoleMapper;
import com.mcc.webagent.mapper.RolePermissionMapper;
import com.mcc.webagent.mapper.SiteMapper;
import com.mcc.webagent.mapper.ToolCallLogMapper;
import com.mcc.webagent.mapper.UserMapper;
import com.mcc.webagent.mapper.UserModelProviderMapper;
import com.mcc.webagent.mapper.UserOAuthIdentityMapper;
import com.mcc.webagent.mapper.UserQuotaLedgerMapper;
import com.mcc.webagent.mapper.UserQuotaMapper;
import com.mcc.webagent.mapper.UserRoleMapper;
import com.mcc.webagent.service.ChannelBindService;
import com.mcc.webagent.service.EmailVerificationService;
import com.mcc.webagent.service.OAuthService;
import com.mcc.webagent.service.UserModelProviderService;
import com.mcc.webagent.service.UserQuotaService;
import com.mcc.webagent.service.UserService;
import io.agentscope.harness.agent.DistributedStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class WebAgentApplicationTests {

    @MockitoBean
    private UserMapper userMapper;

    @MockitoBean
    private RoleMapper roleMapper;

    @MockitoBean
    private PermissionMapper permissionMapper;

    @MockitoBean
    private UserRoleMapper userRoleMapper;

    @MockitoBean
    private RolePermissionMapper rolePermissionMapper;

    @MockitoBean
    private UserOAuthIdentityMapper userOAuthIdentityMapper;

    @MockitoBean
    private UserQuotaMapper userQuotaMapper;

    @MockitoBean
    private UserQuotaLedgerMapper userQuotaLedgerMapper;

    @MockitoBean
    private UserModelProviderMapper userModelProviderMapper;

    @MockitoBean
    private TransactionTemplate transactionTemplate;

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

    @MockitoBean
    private ChannelUserIdentityMapper channelUserIdentityMapper;

    @MockitoBean
    private ChannelConversationBindingMapper channelConversationBindingMapper;

    @MockitoBean
    private ChannelTaskMapper channelTaskMapper;

    @MockitoBean
    private ChannelTaskEventMapper channelTaskEventMapper;

    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;

    @MockitoBean
    private DistributedStore distributedStore;

    @MockitoBean
    private SharedUserMemoryStore sharedUserMemoryStore;

    @Autowired
    private WebAgentProperties properties;

    @Autowired
    private CacheService cacheService;

    @Autowired
    private JwtUtils jwtUtils;

    @Autowired
    private AuthTokenInterceptor authTokenInterceptor;

    @Autowired
    private UserService userService;

    @Autowired
    private UserQuotaService userQuotaService;

    @Autowired
    private UserModelProviderService userModelProviderService;

    @Autowired
    private OAuthService oauthService;

    @Autowired
    private EmailVerificationService emailVerificationService;

    @Autowired
    private ChannelBindService channelBindService;

    @Autowired
    private ChannelRouter channelRouter;

    @Autowired
    @Qualifier("jackson2ObjectMapper")
    private ObjectMapper jackson2ObjectMapper;

    @Autowired
    private JsonMapper jackson3JsonMapper;

    @Autowired
    private ObjectStorageManager objectStorageManager;

    @Test
    void contextLoads() {
        assertThat(properties.getModels().getSlots())
                .containsKeys("chat", "task", "memory", "ppt", "router")
                .doesNotContainKey("builder");
        assertThat(properties.getModels().getSlots().get("router").getModel()).isEqualTo("deepseek-v4.1-flash-1017");
        WebAgentProperties.ModelSlot chatSlot = properties.getModels().getSlots().get("chat");
        assertThat(chatSlot.getProvider()).isNotBlank();
        assertThat(chatSlot.getModel()).isNotBlank();
        assertThat(chatSlot.getBaseUrl()).isNotNull();
        assertThat(chatSlot.getApiKey()).isNotNull();
        assertThat(properties.getMail().getProvider()).isEqualTo("console");
        assertThat(properties.getOauth().getStateTtlSeconds()).isEqualTo(600);
        assertThat(jwtUtils).isNotNull();
        assertThat(authTokenInterceptor).isNotNull();
        assertThat(userService).isNotNull();
        assertThat(userQuotaService).isNotNull();
        assertThat(userModelProviderService).isNotNull();
        assertThat(oauthService).isNotNull();
        assertThat(emailVerificationService).isNotNull();
        assertThat(channelBindService).isNotNull();
        assertThat(channelRouter).isNotNull();
        assertThat(cacheService).isNotNull();
        assertThat(properties.getChannel().getFeishu().isEnabled()).isFalse();
        assertThat(properties.getChannel().getQqBot().isEnabled()).isFalse();
        assertThat(properties.getChannel().getRouter().isEnabled()).isFalse();
        assertThat(jackson2ObjectMapper).isNotNull();
        assertThat(jackson3JsonMapper).isNotNull();
        assertThat(objectStorageManager).isInstanceOf(UnavailableObjectStorageManager.class);
        assertThat(objectStorageManager.isAvailable()).isFalse();
    }
}
