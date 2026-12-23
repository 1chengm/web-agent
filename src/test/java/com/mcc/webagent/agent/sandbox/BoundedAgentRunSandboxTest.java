package com.mcc.webagent.agent.sandbox;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.extensions.sandbox.agentrun.AgentRunSandboxState;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxException;
import io.agentscope.harness.agent.sandbox.SandboxState;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshot;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BoundedAgentRunSandbox} 单元测试：验证分片二进制下载/上传、排除依赖的有界快照持久化与熔断保护。
 *
 * @author web-agent
 * @since 2026-12-22
 */
class BoundedAgentRunSandboxTest {

    @Test
    void shouldDownloadLargeBinaryFileAcrossMultipleChunksWithoutTruncation() throws Exception {
        byte[] expected = new byte[BoundedAgentRunSandbox.DOWNLOAD_CHUNK_BYTES * 2 + 1234];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) (i * 31 + 7);
        }
        AtomicInteger callCount = new AtomicInteger();

        Sandbox delegate = new StubSandbox(new AgentRunSandboxState()) {
            @Override
            public ExecResult exec(RuntimeContext ctx, String command, Integer timeoutSeconds) {
                int idx = callCount.getAndIncrement();
                int offset = idx * BoundedAgentRunSandbox.DOWNLOAD_CHUNK_BYTES;
                int end = Math.min(expected.length, offset + BoundedAgentRunSandbox.DOWNLOAD_CHUNK_BYTES);
                byte[] slice = Arrays.copyOfRange(expected, offset, end);
                int eof = end >= expected.length ? 1 : 0;
                String stdout = expected.length + ":" + eof + ":" + Base64.getEncoder().encodeToString(slice);
                return new ExecResult(0, stdout, "", false);
            }
        };

        BoundedAgentRunSandbox sandbox = new BoundedAgentRunSandbox(delegate);
        byte[] actual = sandbox.downloadFile("/tmp/dist.tar.gz");

        assertEquals(3, callCount.get(), "超过 2*DOWNLOAD_CHUNK_BYTES 的二进制文件应分为 3 片拉取，避免触碰 512KB stdout 截断");
        assertArrayEquals(expected, actual);
        int encodedDownloadChars = ((BoundedAgentRunSandbox.DOWNLOAD_CHUNK_BYTES + 2) / 3) * 4;
        assertTrue(encodedDownloadChars + 64 < 524_288, "单片 Base64 下载输出必须严格低于 AgentRunSandbox 512KB 截断阈值");
        int encodedUploadChars = ((BoundedAgentRunSandbox.UPLOAD_CHUNK_BYTES + 2) / 3) * 4;
        assertTrue(encodedUploadChars + 1024 < 131_072, "单片 Base64 上传参数必须严格低于 Linux MAX_ARG_STRLEN 128KB 上限");
    }

    @Test
    void shouldUploadLargeBinaryFileInMultipleChunksAndPreserveBytes() throws Exception {
        byte[] expected = new byte[BoundedAgentRunSandbox.UPLOAD_CHUNK_BYTES * 2 + 500];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) (i % 251);
        }
        ByteArrayOutputStream assembled = new ByteArrayOutputStream();
        List<String> modes = new ArrayList<>();

        Sandbox delegate = new StubSandbox(new AgentRunSandboxState()) {
            @Override
            public ExecResult exec(RuntimeContext ctx, String command, Integer timeoutSeconds) {
                // 命令尾部为: '<target>' '<mode>' '<base64>'
                String[] quoted = command.split("'");
                // 倒数第二段为 base64，倒数第四段为 mode
                String b64 = quoted[quoted.length - 1];
                String mode = quoted[quoted.length - 3];
                modes.add(mode);
                if (!b64.isEmpty()) {
                    try {
                        assembled.write(Base64.getDecoder().decode(b64));
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }
                return new ExecResult(0, "", "", false);
            }
        };

        BoundedAgentRunSandbox sandbox = new BoundedAgentRunSandbox(delegate);
        sandbox.uploadFile("uploads/report.pdf", expected);

        assertEquals(List.of("wb", "ab", "ab"), modes);
        assertArrayEquals(expected, assembled.toByteArray());
    }

    @Test
    void shouldExcludeDependenciesAndEnforceSizeLimitDuringPersistWorkspace() throws Exception {
        AgentRunSandboxState state = new AgentRunSandboxState();
        state.setWorkspaceRoot("/workspace");
        state.setWorkspaceOnNas(false);
        List<String> commands = new ArrayList<>();
        byte[] fakeTar = "fake-tar-bytes".getBytes();

        Sandbox delegate = new StubSandbox(state) {
            @Override
            public ExecResult exec(RuntimeContext ctx, String command, Integer timeoutSeconds) {
                commands.add(command);
                if (command.contains("stat -c %s")) {
                    return new ExecResult(0, String.valueOf(fakeTar.length) + "\n", "", false);
                }
                if (command.contains("os.path.getsize")) {
                    String b64 = Base64.getEncoder().encodeToString(fakeTar);
                    return new ExecResult(0, fakeTar.length + ":1:" + b64, "", false);
                }
                return new ExecResult(0, "", "", false);
            }
        };

        BoundedAgentRunSandbox sandbox = new BoundedAgentRunSandbox(delegate);
        try (InputStream in = sandbox.persistWorkspace()) {
            assertArrayEquals(fakeTar, in.readAllBytes());
        }

        String tarCmd = commands.get(0);
        for (String exclude : SandboxArchivePolicy.SNAPSHOT_EXCLUDES) {
            assertTrue(tarCmd.contains("--exclude='" + exclude + "'"), "应排除目录: " + exclude);
        }
        assertTrue(tarCmd.contains(" -cf "), "快照应使用标准未压缩 tar 兼容原生 stdin tar xf - 恢复");
        assertTrue(commands.get(commands.size() - 1).contains("rm -f"), "快照读取完成后应清理容器内临时 tar");
    }

    @Test
    void shouldCircuitBreakWhenSnapshotExceedsMaxLimit() {
        AgentRunSandboxState state = new AgentRunSandboxState();
        state.setWorkspaceRoot("/workspace");
        state.setWorkspaceOnNas(false);

        Sandbox delegate = new StubSandbox(state) {
            @Override
            public ExecResult exec(RuntimeContext ctx, String command, Integer timeoutSeconds) {
                if (command.contains("stat -c %s")) {
                    long oversized = SandboxArchivePolicy.MAX_SNAPSHOT_BYTES + 1L;
                    return new ExecResult(0, String.valueOf(oversized), "", false);
                }
                return new ExecResult(0, "", "", false);
            }
        };

        BoundedAgentRunSandbox sandbox = new BoundedAgentRunSandbox(delegate);
        assertThrows(SandboxException.SandboxRuntimeException.class, sandbox::persistWorkspace);
    }

    @Test
    void shouldSkipSnapshotTarWhenWorkspaceIsOnNas() throws Exception {
        AgentRunSandboxState state = new AgentRunSandboxState();
        state.setWorkspaceRoot("/mnt/nas/workspace");
        state.setWorkspaceOnNas(true);
        AtomicBoolean execCalled = new AtomicBoolean(false);

        Sandbox delegate = new StubSandbox(state) {
            @Override
            public ExecResult exec(RuntimeContext ctx, String command, Integer timeoutSeconds) {
                execCalled.set(true);
                return new ExecResult(0, "", "", false);
            }
        };

        BoundedAgentRunSandbox sandbox = new BoundedAgentRunSandbox(delegate);
        try (InputStream in = sandbox.persistWorkspace()) {
            assertEquals(0, in.readAllBytes().length);
        }
        assertTrue(!execCalled.get(), "挂载 NAS/OSS 时不应执行 tar 打包");
    }

    @Test
    void shouldPersistBoundedSnapshotOnceDuringStopAndRestoreSnapshotRef() throws Exception {
        AgentRunSandboxState state = new AgentRunSandboxState();
        state.setWorkspaceRoot("/workspace");
        state.setWorkspaceOnNas(false);
        byte[] fakeTar = "bounded-snapshot".getBytes();
        AtomicReference<byte[]> persistedBytes = new AtomicReference<>();
        AtomicBoolean delegateSawNullSnapshot = new AtomicBoolean(false);

        SandboxSnapshot snapshot = new SandboxSnapshot() {
            @Override
            public String getType() {
                return "test";
            }

            @Override
            public String getId() {
                return "snap-1";
            }

            @Override
            public boolean isPersistenceEnabled() {
                return true;
            }

            @Override
            public boolean isRestorable() {
                return true;
            }

            @Override
            public void persist(InputStream archive) throws Exception {
                persistedBytes.set(archive.readAllBytes());
            }

            @Override
            public InputStream restore() {
                return InputStream.nullInputStream();
            }
        };
        state.setSnapshot(snapshot);

        Sandbox delegate = new StubSandbox(state) {
            @Override
            public void stop() {
                delegateSawNullSnapshot.set(getState().getSnapshot() == null);
            }

            @Override
            public ExecResult exec(RuntimeContext ctx, String command, Integer timeoutSeconds) {
                if (command.contains("stat -c %s")) {
                    return new ExecResult(0, String.valueOf(fakeTar.length), "", false);
                }
                if (command.contains("os.path.getsize")) {
                    return new ExecResult(0, fakeTar.length + ":1:" + Base64.getEncoder().encodeToString(fakeTar), "", false);
                }
                return new ExecResult(0, "", "", false);
            }
        };

        BoundedAgentRunSandbox sandbox = new BoundedAgentRunSandbox(delegate);
        sandbox.stop();

        assertArrayEquals(fakeTar, persistedBytes.get());
        assertTrue(delegateSawNullSnapshot.get(), "委托 delegate.stop() 时应临时摘除 snapshot 防止官方二次裸 tar");
        assertEquals(snapshot, state.getSnapshot(), "stop() 结束后应还原 state.snapshot 引用");
    }

    @Test
    void shouldSkipPersistWorkspaceInStopWhenDelegateNotRunning() throws Exception {
        AgentRunSandboxState state = new AgentRunSandboxState();
        state.setWorkspaceRoot("/workspace");
        AtomicBoolean execCalled = new AtomicBoolean(false);
        state.setSnapshot(new SandboxSnapshot() {
            @Override
            public String getType() {
                return "test";
            }

            @Override
            public String getId() {
                return "snap-unstarted";
            }

            @Override
            public boolean isPersistenceEnabled() {
                return true;
            }

            @Override
            public boolean isRestorable() {
                return false;
            }

            @Override
            public void persist(InputStream archive) {
                throw new AssertionError("未启动成功的沙箱不应触发 snapshot.persist");
            }

            @Override
            public InputStream restore() {
                return InputStream.nullInputStream();
            }
        });

        Sandbox delegate = new StubSandbox(state) {
            @Override
            public boolean isRunning() {
                return false;
            }

            @Override
            public ExecResult exec(RuntimeContext ctx, String command, Integer timeoutSeconds) {
                execCalled.set(true);
                return new ExecResult(0, "", "", false);
            }
        };

        BoundedAgentRunSandbox sandbox = new BoundedAgentRunSandbox(delegate);
        sandbox.stop();

        assertTrue(!execCalled.get(), "未启动成功的沙箱 stop 时不应调用 MCP exec 打包快照");
    }

    @Test
    void shouldHoistNestedDataStatusFromAliyunAgentRunDataPlaneResponse() {
        String wrapped = "{\"code\":\"SUCCESS\",\"requestId\":\"req-1\",\"data\":{\"sandboxId\":\"sb-1\",\"status\":\"READY\"}}";
        String hoisted = BoundedAgentRunSandboxClient.hoistNestedStatusIfPresent(wrapped);
        assertTrue(hoisted.contains("\"status\":\"READY\""));
        assertTrue(hoisted.contains("\"code\":\"SUCCESS\""));

        String flat = "{\"sandboxId\":\"sb-1\",\"status\":\"RUNNING\"}";
        assertEquals(flat, BoundedAgentRunSandboxClient.hoistNestedStatusIfPresent(flat));
        assertEquals("not-json", BoundedAgentRunSandboxClient.hoistNestedStatusIfPresent("not-json"));
    }

    @Test
    void shouldConfigureHighConcurrencyHttpClientAndFilterJsonContentType() {
        okhttp3.OkHttpClient client = BoundedAgentRunSandboxClient.createSharedHttpClient(30, 120);
        assertEquals(BoundedAgentRunSandboxClient.MAX_REQUESTS, client.dispatcher().getMaxRequests());
        assertEquals(BoundedAgentRunSandboxClient.MAX_REQUESTS_PER_HOST, client.dispatcher().getMaxRequestsPerHost());

        assertTrue(BoundedAgentRunSandboxClient.isJsonContentType(okhttp3.MediaType.get("application/json; charset=utf-8")));
        assertTrue(BoundedAgentRunSandboxClient.isJsonContentType(okhttp3.MediaType.get("application/problem+json")));
        assertTrue(!BoundedAgentRunSandboxClient.isJsonContentType(okhttp3.MediaType.get("application/octet-stream")));
        assertTrue(!BoundedAgentRunSandboxClient.isJsonContentType(okhttp3.MediaType.get("text/plain")));
    }

    @Test
    void shouldInterceptSlowProjectionInStartAndApplyFastGzipProjection() throws Exception {
        java.nio.file.Path tempDir = java.nio.file.Files.createTempDirectory("wa-proj-test-");
        java.nio.file.Path skillDir = tempDir.resolve("skills");
        try {
            java.nio.file.Files.createDirectories(skillDir);
            java.nio.file.Files.writeString(skillDir.resolve("SKILL.md"), "# Demo Skill\n".repeat(500));
            io.agentscope.harness.agent.sandbox.layout.WorkspaceProjectionEntry projEntry =
                    new io.agentscope.harness.agent.sandbox.layout.WorkspaceProjectionEntry();
            projEntry.setSourceRoot(tempDir.toString());
            projEntry.setIncludeRoots(List.of("skills"));

            WorkspaceSpec wsSpec = new WorkspaceSpec();
            wsSpec.setRoot("/tmp/workspace");
            wsSpec.setEntries(new java.util.LinkedHashMap<>(java.util.Map.of(".projection", projEntry)));

            AgentRunSandboxState state = new AgentRunSandboxState();
            state.setWorkspaceRoot("/tmp/workspace");
            state.setWorkspaceSpec(wsSpec);

            AtomicReference<String> hashSeenByDelegateStart = new AtomicReference<>();
            List<String> executedCmds = new ArrayList<>();
            Sandbox delegate = new StubSandbox(state) {
                @Override
                public void start() {
                    hashSeenByDelegateStart.set(getState().getWorkspaceProjectionHash());
                }

                @Override
                public ExecResult exec(RuntimeContext ctx, String command, Integer timeoutSeconds) {
                    executedCmds.add(command);
                    return new ExecResult(0, "", "", false);
                }
            };

            BoundedAgentRunSandbox sandbox = new BoundedAgentRunSandbox(delegate);
            sandbox.start();

            assertTrue(hashSeenByDelegateStart.get() != null && !hashSeenByDelegateStart.get().isBlank(),
                    "delegate.start() 应看到预置好的 projectionHash 以跳过官方 4KB 慢速分片");
            assertTrue(executedCmds.stream().anyMatch(c -> c.contains("tar -xzf /tmp/.wa-proj.tar.gz -C '/tmp/workspace'")),
                    "应以 gzip 压缩 + tar -xzf 快速解压至 /tmp/workspace");
        } finally {
            java.nio.file.Files.deleteIfExists(skillDir.resolve("SKILL.md"));
            java.nio.file.Files.deleteIfExists(skillDir);
            java.nio.file.Files.deleteIfExists(tempDir);
        }
    }

    private static class StubSandbox implements Sandbox {

        private final SandboxState state;

        StubSandbox(SandboxState state) {
            this.state = state;
            if (state.getWorkspaceSpec() == null) {
                WorkspaceSpec spec = new WorkspaceSpec();
                spec.setRoot("/workspace");
                state.setWorkspaceSpec(spec);
            }
        }

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public void close() {
        }

        @Override
        public boolean isRunning() {
            return true;
        }

        @Override
        public SandboxState getState() {
            return state;
        }

        @Override
        public ExecResult exec(RuntimeContext ctx, String command, Integer timeoutSeconds) {
            return new ExecResult(0, "", "", false);
        }

        @Override
        public InputStream persistWorkspace() {
            return InputStream.nullInputStream();
        }

        @Override
        public void hydrateWorkspace(InputStream archive) {
        }
    }
}
