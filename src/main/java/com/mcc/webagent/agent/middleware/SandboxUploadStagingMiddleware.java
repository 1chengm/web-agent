package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.sandbox.SandboxArchivePolicy;
import com.mcc.webagent.manager.ArtifactManager;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 沙箱用户附件同步中间件（无状态，与 {@link TaskCircuitBreakerMiddleware} 平级）：
 * 直接从框架原生 {@link RuntimeContext} 读取 {@link AbstractFilesystem} 与 {@link TurnExecutionContext}，
 * 优先经阿里云 OSS 预签名 URL 在容器内差量 {@code curl} 直拉至 {@code uploads/}（零后端 JVM 内存），
 * 未启用预签名或离线环境自动差量降级为内存上传。
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SandboxUploadStagingMiddleware implements MiddlewareBase {

    private static final int UPLOAD_SYNC_TIMEOUT_SECONDS = 180;

    private final ArtifactManager artifactManager;

    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent, RuntimeContext rc, AgentInput input, Function<AgentInput, Flux<AgentEvent>> next) {
        TurnExecutionContext turnCtx = rc != null ? rc.get(TurnExecutionContext.class) : null;
        AbstractFilesystem rawFs = rc != null ? rc.get(AbstractFilesystem.class) : null;
        if (turnCtx != null && rawFs instanceof AbstractSandboxFilesystem fs) {
            List<ArtifactManager.StagedUploadRef> refs = artifactManager.listStagedUploadRefs(
                    turnCtx.userId(), turnCtx.conversationId(), turnCtx.attachmentIds());
            if (refs != null && !refs.isEmpty()) {
                stageUploadsIntoSandbox(fs, rc, refs);
            }
        }
        return next.apply(input);
    }

    public void stageUploadsIntoSandbox(
            AbstractSandboxFilesystem fs, RuntimeContext rc, List<ArtifactManager.StagedUploadRef> refs) {
        List<ArtifactManager.StagedUploadRef> presigned = new ArrayList<>();
        List<ArtifactManager.StagedUploadRef> directFallback = new ArrayList<>();
        for (ArtifactManager.StagedUploadRef ref : refs) {
            if (StringUtils.hasText(ref.presignedUrl())) {
                presigned.add(ref);
            } else {
                directFallback.add(ref);
            }
        }

        if (!presigned.isEmpty()) {
            ExecuteResponse resp = fs.execute(rc, buildPresignedCurlScript(presigned), UPLOAD_SYNC_TIMEOUT_SECONDS);
            if (resp == null || !resp.isSuccess()) {
                log.warn("沙箱通过预签名 URL 拉取附件失败，自动降级为内存传输：output={}",
                        resp != null ? resp.output() : "null");
                directFallback.addAll(presigned);
            }
        }

        if (!directFallback.isEmpty()) {
            uploadMissingFilesFromStorage(fs, rc, directFallback);
        }
    }

    static String buildPresignedCurlScript(List<ArtifactManager.StagedUploadRef> refs) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("set -e\nmkdir -p uploads\n");
        for (ArtifactManager.StagedUploadRef ref : refs) {
            String target = SandboxArchivePolicy.shellSingleQuote(ref.containerPath());
            String tmp = SandboxArchivePolicy.shellSingleQuote("uploads/.tmp-" + ref.safeFilename());
            String url = SandboxArchivePolicy.shellSingleQuote(ref.presignedUrl());
            sb.append("[ -f ").append(target).append(" ] || (curl -fsSL --connect-timeout 15 --max-time 120 ")
                    .append(url).append(" -o ").append(tmp)
                    .append(" && mv ").append(tmp).append(' ').append(target).append(")\n");
        }
        return sb.toString();
    }

    private void uploadMissingFilesFromStorage(
            AbstractSandboxFilesystem fs, RuntimeContext rc, List<ArtifactManager.StagedUploadRef> refs) {
        Set<String> existing = listExistingUploadFilenames(fs, rc);
        List<Map.Entry<String, byte[]>> entries = new ArrayList<>();
        for (ArtifactManager.StagedUploadRef ref : refs) {
            if (existing.contains(ref.safeFilename())) {
                continue;
            }
            byte[] bytes = artifactManager.readObjectBytes(ref.bucket(), ref.objectKey());
            if (bytes != null) {
                entries.add(Map.entry(ref.containerPath(), bytes));
            }
        }
        if (!entries.isEmpty()) {
            fs.uploadFiles(rc, entries);
        }
    }

    private static Set<String> listExistingUploadFilenames(AbstractSandboxFilesystem fs, RuntimeContext rc) {
        ExecuteResponse resp = fs.execute(rc, "ls -1 uploads 2>/dev/null || true", 15);
        if (resp == null || !resp.isSuccess() || !StringUtils.hasText(resp.output())) {
            return Set.of();
        }
        Set<String> names = new HashSet<>();
        for (String line : resp.output().split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                names.add(trimmed);
            }
        }
        return names;
    }
}
