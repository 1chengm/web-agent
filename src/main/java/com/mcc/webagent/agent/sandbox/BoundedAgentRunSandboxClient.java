package com.mcc.webagent.agent.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mcc.webagent.common.util.JsonUtils;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxClient;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxClientOptions;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxState;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 继承官方 {@link AgentRunSandboxClient}（对齐 {@link StdinDockerSandboxClient}）：
 * <ol>
 *   <li>将创建/恢复的沙箱包装为 {@link BoundedAgentRunSandbox}；</li>
 *   <li>提供面向高并发（100+ 同 Host 沙箱）调优的共享 {@link OkHttpClient} 连接池与分发器；</li>
 *   <li>SDK 2.0.5 兼容补丁：仅对 JSON 响应将阿里云 {@code {"code":"SUCCESS","data":{"status":"READY"}}} 的嵌套状态提升至根节点。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-22
 */
public class BoundedAgentRunSandboxClient extends AgentRunSandboxClient {

    static final int MAX_IDLE_CONNECTIONS = 128;
    static final long KEEP_ALIVE_MINUTES = 5L;
    static final int MAX_REQUESTS = 256;
    static final int MAX_REQUESTS_PER_HOST = 128;

    private static final MediaType APPLICATION_JSON = MediaType.get("application/json; charset=utf-8");

    public BoundedAgentRunSandboxClient(AgentRunSandboxClientOptions defaultOptions) {
        super(defaultOptions, null);
    }

    @Override
    public Sandbox create(
            WorkspaceSpec workspaceSpec,
            SandboxSnapshotSpec snapshotSpec,
            AgentRunSandboxClientOptions options) {
        return new BoundedAgentRunSandbox(super.create(workspaceSpec, snapshotSpec, options));
    }

    @Override
    public Sandbox resume(SandboxState state) {
        return new BoundedAgentRunSandbox(super.resume(state));
    }

    /**
     * 构造单例复用的高并发 DataPlane {@link OkHttpClient}（避免 OkHttp 默认同 Host=5 的连接池瓶颈）。
     */
    public static OkHttpClient createSharedHttpClient(int connectTimeoutSeconds, int readTimeoutSeconds) {
        Dispatcher dispatcher = new Dispatcher();
        dispatcher.setMaxRequests(MAX_REQUESTS);
        dispatcher.setMaxRequestsPerHost(MAX_REQUESTS_PER_HOST);

        return new OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(new ConnectionPool(MAX_IDLE_CONNECTIONS, KEEP_ALIVE_MINUTES, TimeUnit.MINUTES))
                .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
                .addInterceptor(chain -> {
                    Response response = chain.proceed(chain.request());
                    ResponseBody body = response.body();
                    if (!response.isSuccessful() || body == null || !isJsonContentType(body.contentType())) {
                        return response;
                    }
                    MediaType contentType = body.contentType();
                    String normalized = hoistNestedStatusIfPresent(body.string());
                    return response.newBuilder()
                            .body(ResponseBody.create(normalized, contentType != null ? contentType : APPLICATION_JSON))
                            .build();
                })
                .build();
    }

    static boolean isJsonContentType(MediaType contentType) {
        if (contentType == null) {
            return true;
        }
        String subtype = contentType.subtype().toLowerCase(Locale.ROOT);
        return "json".equals(subtype) || subtype.endsWith("+json");
    }

    /**
     * 当响应根节点缺少 {@code status/state} 且 {@code data} 对象包含对应文本字段时，将其提升至根节点。
     */
    static String hoistNestedStatusIfPresent(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            return rawBody;
        }
        try {
            JsonNode root = JsonUtils.readTree(rawBody);
            if (!(root instanceof ObjectNode obj) || hasText(obj, "status") || hasText(obj, "state")) {
                return rawBody;
            }
            JsonNode data = obj.get("data");
            if (data == null || !data.isObject()) {
                return rawBody;
            }
            boolean modified = false;
            if (hasText(data, "status")) {
                obj.put("status", data.get("status").asText());
                modified = true;
            }
            if (hasText(data, "state")) {
                obj.put("state", data.get("state").asText());
                modified = true;
            }
            return modified ? JsonUtils.toJson(obj) : rawBody;
        } catch (Exception ignored) {
            return rawBody;
        }
    }

    private static boolean hasText(JsonNode node, String field) {
        JsonNode val = node.get(field);
        return val != null && val.isTextual() && !val.asText().isBlank();
    }
}
