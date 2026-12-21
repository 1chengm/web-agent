package com.mcc.webagent.agent.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxClient;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxClientOptions;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxClient;
import io.agentscope.harness.agent.sandbox.SandboxState;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.util.concurrent.TimeUnit;

/**
 * 装饰官方 {@link AgentRunSandboxClient}，在 {@code create} / {@code resume} 返回时自动包装为
 * {@link BoundedAgentRunSandbox}（对齐 {@link StdinDockerSandboxClient}），并注入 DataPlane 响应适配拦截器：
 * 阿里云 AgentRun {@code GET /sandboxes/{id}} 返回 {@code {"code":"SUCCESS","data":{"status":"READY",...}}}，
 * 而 AgentScope 2.0.5 {@code AgentRunDataPlaneHttp.textStatus} 仅读取根节点 {@code status/state}，
 * 拦截器将嵌套 {@code data.status/state} 提升至根节点以消除 300s 轮询超时（{@code last status=null}）。
 *
 * @author web-agent
 * @since 2026-12-22
 */
public class BoundedAgentRunSandboxClient implements SandboxClient<AgentRunSandboxClientOptions> {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MediaType APPLICATION_JSON = MediaType.get("application/json; charset=utf-8");

    private final AgentRunSandboxClient delegate;

    public BoundedAgentRunSandboxClient(AgentRunSandboxClientOptions defaultOptions) {
        if (defaultOptions != null && defaultOptions.getHttpClient() == null) {
            defaultOptions.setHttpClient(buildStatusUnwrappingHttpClient(defaultOptions));
        }
        this.delegate = new AgentRunSandboxClient(defaultOptions, null);
    }

    @Override
    public Sandbox create(
            WorkspaceSpec workspaceSpec,
            SandboxSnapshotSpec snapshotSpec,
            AgentRunSandboxClientOptions options) {
        return new BoundedAgentRunSandbox(delegate.create(workspaceSpec, snapshotSpec, options));
    }

    @Override
    public Sandbox resume(SandboxState state) {
        return new BoundedAgentRunSandbox(delegate.resume(state));
    }

    @Override
    public void delete(Sandbox sandbox) {
        delegate.delete(sandbox);
    }

    @Override
    public String serializeState(SandboxState state) {
        return delegate.serializeState(state);
    }

    @Override
    public SandboxState deserializeState(String serialized) {
        return delegate.deserializeState(serialized);
    }

    @Override
    public SandboxState deserializeState(String serialized, SandboxSnapshotSpec snapshotSpec) {
        return delegate.deserializeState(serialized, snapshotSpec);
    }

    private static OkHttpClient buildStatusUnwrappingHttpClient(AgentRunSandboxClientOptions options) {
        return new OkHttpClient.Builder()
                .connectTimeout(options.getConnectTimeoutSeconds(), TimeUnit.SECONDS)
                .readTimeout(options.getReadTimeoutSeconds(), TimeUnit.SECONDS)
                .addInterceptor(chain -> {
                    Response response = chain.proceed(chain.request());
                    if (!response.isSuccessful() || response.body() == null) {
                        return response;
                    }
                    MediaType contentType = response.body().contentType();
                    String raw = response.body().string();
                    String normalized = hoistNestedStatusIfPresent(raw);
                    return response.newBuilder()
                            .body(ResponseBody.create(normalized, contentType != null ? contentType : APPLICATION_JSON))
                            .build();
                })
                .build();
    }

    /**
     * 兼容阿里云 AgentRun DataPlane 响应包装格式：当根节点缺失 {@code status/state} 且 {@code data} 对象内包含文本态
     * {@code status/state} 时，将其提升至根节点供 {@code AgentRunDataPlaneHttp.waitUntilReady} 正确识别。
     */
    static String hoistNestedStatusIfPresent(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            return rawBody;
        }
        try {
            JsonNode root = JSON.readTree(rawBody);
            if (!(root instanceof ObjectNode obj)) {
                return rawBody;
            }
            if (hasTextualField(obj, "status") || hasTextualField(obj, "state")) {
                return rawBody;
            }
            JsonNode data = obj.get("data");
            if (data == null || !data.isObject()) {
                return rawBody;
            }
            boolean modified = false;
            if (hasTextualField(data, "status")) {
                obj.put("status", data.get("status").asText());
                modified = true;
            }
            if (hasTextualField(data, "state")) {
                obj.put("state", data.get("state").asText());
                modified = true;
            }
            return modified ? JSON.writeValueAsString(obj) : rawBody;
        } catch (Exception ignored) {
            return rawBody;
        }
    }

    private static boolean hasTextualField(JsonNode node, String field) {
        JsonNode val = node.get(field);
        return val != null && val.isTextual() && !val.asText().isBlank();
    }
}
