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
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.util.concurrent.TimeUnit;

/**
 * 继承官方 {@link AgentRunSandboxClient}（对齐 {@link StdinDockerSandboxClient}），
 * 仅做两件事：将创建/恢复的沙箱包装为 {@link BoundedAgentRunSandbox}，并提供复用连接池的 DataPlane 状态解包 {@link OkHttpClient}
 * （兼容阿里云 {@code {"code":"SUCCESS","data":{"status":"READY"}}} 包装响应，修复 SDK 2.0.5 仅读根节点 {@code status} 导致的 300s 超时）。
 *
 * @author web-agent
 * @since 2026-12-22
 */
public class BoundedAgentRunSandboxClient extends AgentRunSandboxClient {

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
     * 构造单例复用的 DataPlane {@link OkHttpClient}，避免每轮请求重复创建连接池与后台线程池。
     */
    public static OkHttpClient createSharedHttpClient(int connectTimeoutSeconds, int readTimeoutSeconds) {
        return new OkHttpClient.Builder()
                .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
                .addInterceptor(chain -> {
                    Response response = chain.proceed(chain.request());
                    if (!response.isSuccessful() || response.body() == null) {
                        return response;
                    }
                    MediaType contentType = response.body().contentType();
                    String normalized = hoistNestedStatusIfPresent(response.body().string());
                    return response.newBuilder()
                            .body(ResponseBody.create(normalized, contentType != null ? contentType : APPLICATION_JSON))
                            .build();
                })
                .build();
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
