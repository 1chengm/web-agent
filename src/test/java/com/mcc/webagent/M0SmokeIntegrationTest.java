package com.mcc.webagent;

import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.manager.ObjectStorageManager;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.state.AgentState;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.remote.store.StoreItem;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("smoke")
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "DASHSCOPE_API_KEY", matches = ".+")
@EnabledIfEnvironmentVariable(named = "SPRING_DATASOURCE_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "SPRING_DATA_REDIS_HOST", matches = ".+")
@EnabledIfEnvironmentVariable(named = "MINIO_ENDPOINT", matches = ".+")
@EnabledIfEnvironmentVariable(named = "MINIO_ACCESS_KEY", matches = ".+")
class M0SmokeIntegrationTest {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private DistributedStore distributedStore;

    @Autowired
    private SharedUserMemoryStore sharedUserMemoryStore;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private ObjectStorageManager objectStorageManager;

    @Value("${webagent.dashscope.api-key}")
    private String dashscopeApiKey;

    @Value("${webagent.dashscope.base-url:}")
    private String dashscopeBaseUrl;

    @Value("${webagent.models.slots.chat.model:qwen-plus}")
    private String chatModelName;

    @Value("${webagent.minio.bucket:web-agent}")
    private String minioBucket;

    private DashScopeChatModel buildChatModel() {
        DashScopeChatModel.Builder builder = DashScopeChatModel.builder()
                .apiKey(dashscopeApiKey)
                .modelName(chatModelName)
                .stream(true);
        if (dashscopeBaseUrl != null && !dashscopeBaseUrl.isBlank()) {
            builder.baseUrl(dashscopeBaseUrl);
        }
        return builder.build();
    }

    @Test
    void pgAgentStateAndBaseStoreSurviveRestart(@TempDir Path tempDir1, @TempDir Path tempDir2) {
        assertThat(dataSource).isNotNull();
        assertThat(distributedStore).isNotNull();
        assertThat(sharedUserMemoryStore).isNotNull();

        String runId = UUID.randomUUID().toString().substring(0, 8);
        String userId = "smoke-user-" + runId;
        String sessionId = "smoke-sess-" + runId;
        String secret = "SMOKE_TOKEN_" + runId;

        try {
            try (HarnessAgent agent1 = HarnessAgent.builder()
                    .agentId("chat")
                    .name("chat")
                    .workspace(tempDir1)
                    .model(buildChatModel())
                    .distributedStore(distributedStore)
                    .filesystem(new RemoteFilesystemSpec(sharedUserMemoryStore).isolationScope(IsolationScope.USER))
                    .disableShellTool()
                    .disableWebTools()
                    .build()) {

                RuntimeContext ctx1 = RuntimeContext.builder().userId(userId).sessionId(sessionId).build();
                Msg reply1 = agent1.call(
                                Msg.builder()
                                        .role(MsgRole.USER)
                                        .textContent("Remember this exact verification token: " + secret + ". Reply with ACK.")
                                        .build(),
                                ctx1)
                        .block(Duration.ofSeconds(60));
                assertThat(reply1).isNotNull();
                assertThat(reply1.getTextContent()).isNotBlank();

                new RemoteFilesystemSpec(sharedUserMemoryStore)
                        .isolationScope(IsolationScope.USER)
                        .toFilesystem(tempDir1, "chat", IsolationScope.USER.toNamespaceFactory())
                        .write(ctx1, "MEMORY.md", "User prefers " + secret);
            }

            try (HarnessAgent agent2 = HarnessAgent.builder()
                    .agentId("chat")
                    .name("chat")
                    .workspace(tempDir2)
                    .model(buildChatModel())
                    .distributedStore(distributedStore)
                    .filesystem(new RemoteFilesystemSpec(sharedUserMemoryStore).isolationScope(IsolationScope.USER))
                    .disableShellTool()
                    .disableWebTools()
                    .build()) {

                AgentState restoredState = agent2.getDelegate().getAgentState(userId, sessionId);
                assertThat(restoredState).isNotNull();
                assertThat(restoredState.getContext().size()).isGreaterThanOrEqualTo(2);
                assertThat(restoredState.getContext().stream()
                        .map(Msg::getTextContent)
                        .anyMatch(text -> text != null && text.contains(secret)))
                        .isTrue();

                Msg reply2 = agent2.call(
                                Msg.builder()
                                        .role(MsgRole.USER)
                                        .textContent("What exact verification token did I ask you to remember?")
                                        .build(),
                                RuntimeContext.builder().userId(userId).sessionId(sessionId).build())
                        .block(Duration.ofSeconds(60));
                assertThat(reply2).isNotNull();
                assertThat(reply2.getTextContent()).contains(secret);

                ReadResult mem = new RemoteFilesystemSpec(sharedUserMemoryStore)
                        .isolationScope(IsolationScope.USER)
                        .toFilesystem(tempDir2, "web-app", IsolationScope.USER.toNamespaceFactory())
                        .read(RuntimeContext.builder().userId(userId).sessionId("other").build(), "MEMORY.md", 0, 100);
                assertThat(mem.isSuccess()).isTrue();
                assertThat(mem.fileData().content()).contains(secret);
            }
        } finally {
            distributedStore.agentStateStore().delete(userId, sessionId);
            sharedUserMemoryStore.delete(List.of("agents", "chat", "users", userId, "root"), "/MEMORY.md");
            List<String> memoryNamespace = List.of("agents", "chat", "users", userId, "memory");
            for (StoreItem item : sharedUserMemoryStore.search(memoryNamespace, 100, 0)) {
                sharedUserMemoryStore.delete(memoryNamespace, item.key());
            }
        }
    }

    @Test
    void redisReadWriteAndStreamRoundtrip() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String kvKey = "smoke:m0:kv:" + suffix;
        String streamKey = "smoke:m0:stream:" + suffix;
        try {
            redisTemplate.opsForValue().set(kvKey, "ok-" + suffix, Duration.ofSeconds(60));
            assertThat(redisTemplate.opsForValue().get(kvKey)).isEqualTo("ok-" + suffix);

            redisTemplate.opsForStream().add(
                    StreamRecords.string(Map.of("type", "turn_start", "seq", "1"))
                            .withStreamKey(streamKey));
            List<MapRecord<String, Object, Object>> entries =
                    redisTemplate.opsForStream().range(streamKey, Range.unbounded());
            assertThat(entries).hasSize(1);
            assertThat(entries.get(0).getValue()).containsEntry("type", "turn_start");
        } finally {
            redisTemplate.delete(List.of(kvKey, streamKey));
        }
    }

    @Test
    void minioAndDashScopeConcurrentCoexistence() throws Exception {
        byte[] payload = ("smoke-minio-" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        String objectKey = "smoke/m0-" + UUID.randomUUID() + ".bin";

        CompletableFuture<byte[]> minioFuture = CompletableFuture.supplyAsync(() -> {
            objectStorageManager.ensureBucket(minioBucket);
            objectStorageManager.putBytes(minioBucket, objectKey, payload, "application/octet-stream");
            try (InputStream in = objectStorageManager.getObject(minioBucket, objectKey)) {
                return in.readAllBytes();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        CompletableFuture<String> dashScopeFuture = CompletableFuture.supplyAsync(() -> {
            List<ChatResponse> responses = buildChatModel()
                    .stream(
                            List.of(Msg.builder().role(MsgRole.USER).textContent("Reply with OK").build()),
                            List.of(),
                            GenerateOptions.builder().build())
                    .collectList()
                    .block(Duration.ofSeconds(60));
            assertThat(responses).isNotNull().isNotEmpty();
            StringBuilder text = new StringBuilder();
            for (ChatResponse resp : responses) {
                if (resp.getContent() != null) {
                    for (ContentBlock block : resp.getContent()) {
                        if (block instanceof TextBlock tb && tb.getText() != null) {
                            text.append(tb.getText());
                        }
                    }
                }
            }
            return text.toString();
        });

        try {
            CompletableFuture.allOf(minioFuture, dashScopeFuture).join();
            assertThat(minioFuture.get()).isEqualTo(payload);
            assertThat(dashScopeFuture.get()).isNotBlank();
        } finally {
            try {
                objectStorageManager.deleteObject(minioBucket, objectKey);
            } catch (Exception ignored) {
                // Best-effort cleanup if upload failed before completion
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OPENAI_API_KEY", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "OPENAI_BASE_URL", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "OPENAI_MODEL", matches = ".+")
    void openAiCompatibleModelConnectivity() {
        String apiKey = System.getenv("OPENAI_API_KEY");
        String baseUrl = System.getenv("OPENAI_BASE_URL");
        String modelName = System.getenv("OPENAI_MODEL");

        OpenAIChatModel model = OpenAIChatModel.builder()
                .apiKey(apiKey)
                .baseUrl(baseUrl)
                .modelName(modelName)
                .stream(true)
                .build();

        List<ChatResponse> responses = model
                .stream(
                        List.of(Msg.builder().role(MsgRole.USER).textContent("Reply with OK").build()),
                        List.of(),
                        GenerateOptions.builder().build())
                .collectList()
                .block(Duration.ofSeconds(60));

        assertThat(responses).isNotNull().isNotEmpty();
        StringBuilder text = new StringBuilder();
        for (ChatResponse resp : responses) {
            if (resp.getContent() != null) {
                for (ContentBlock block : resp.getContent()) {
                    if (block instanceof TextBlock tb && tb.getText() != null) {
                        text.append(tb.getText());
                    }
                }
            }
        }
        assertThat(text.toString()).isNotBlank();
    }
}
