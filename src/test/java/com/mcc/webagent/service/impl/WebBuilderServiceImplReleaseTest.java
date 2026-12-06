package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.context.TurnBuildContext;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.sandbox.PinnedSandboxFilesystem;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.SandboxLease;
import io.agentscope.harness.agent.sandbox.SandboxManager;
import org.junit.jupiter.api.Test;
import reactor.core.Exceptions;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WebBuilderServiceImpl} 沙箱释放与中断收尾单元测试：
 * 验证构建超时/被中断时临时清除中断位完成容器销毁与租约释放、跳过损坏工作区快照持久化，以及恢复原中断标志。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class WebBuilderServiceImplReleaseTest {

    @Test
    void interruptedReleaseClearsFlagForShutdownSkipsSnapshotAndRestoresFlag() throws Exception {
        WebBuilderServiceImpl service = new WebBuilderServiceImpl(
                new WebAgentProperties(), null, null, null, null, null, null);

        TurnBuildContext ctx = new TurnBuildContext(
                1L, 10L, 72L, 9L, mock(AgentEventMapper.class),
                new AtomicBoolean(false), new AtomicReference<>(), "");
        PinnedSandboxFilesystem pinnedFs = mock(PinnedSandboxFilesystem.class);
        Sandbox sandbox = mock(Sandbox.class);
        SandboxLease lease = mock(SandboxLease.class);
        SandboxAcquireResult acquireResult = SandboxAcquireResult.selfManaged(sandbox, lease);
        SandboxManager sandboxManager = mock(SandboxManager.class);
        SandboxContext sandboxContext = mock(SandboxContext.class);
        RuntimeContext builderCtx = RuntimeContext.builder().userId("1").sessionId("webapp:site-9").build();

        AtomicBoolean interruptedDuringShutdown = new AtomicBoolean(true);
        doAnswer(inv -> {
            interruptedDuringShutdown.set(Thread.currentThread().isInterrupted());
            return null;
        }).when(sandbox).shutdown();

        Thread.currentThread().interrupt();
        try {
            service.releaseAndPersistSandbox(
                    ctx, pinnedFs, sandbox, acquireResult, sandboxManager, sandboxContext, builderCtx, true);

            // 收尾完成后应恢复原线程中断标志
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            // 清理当前测试线程的中断标志，避免污染后续用例
            Thread.interrupted();
        }

        // shutdown 执行期间中断标志已被临时清除，确保 docker stop/rm 不被立刻打断
        assertThat(interruptedDuringShutdown.get()).isFalse();
        verify(sandbox).shutdown();
        verify(lease).close();
        // 跳过快照持久化与清理命令，不把损坏工作区覆盖写入数据库
        verify(pinnedFs, never()).execute(any(), anyString(), anyInt());
        verify(sandboxManager, never()).release(any());
        verify(sandboxManager, never()).persistState(any(), any(), any());
    }

    @Test
    void normalReleaseCleansWorkspaceAndPersistsSnapshot() throws Exception {
        WebBuilderServiceImpl service = new WebBuilderServiceImpl(
                new WebAgentProperties(), null, null, null, null, null, null);

        TurnBuildContext ctx = new TurnBuildContext(
                1L, 10L, 73L, 9L, mock(AgentEventMapper.class),
                new AtomicBoolean(false), new AtomicReference<>(), "");
        PinnedSandboxFilesystem pinnedFs = mock(PinnedSandboxFilesystem.class);
        when(pinnedFs.execute(any(), anyString(), anyInt())).thenReturn(new ExecuteResponse("", 0, false));
        Sandbox sandbox = mock(Sandbox.class);
        SandboxLease lease = mock(SandboxLease.class);
        SandboxAcquireResult acquireResult = SandboxAcquireResult.selfManaged(sandbox, lease);
        SandboxManager sandboxManager = mock(SandboxManager.class);
        SandboxContext sandboxContext = mock(SandboxContext.class);
        RuntimeContext builderCtx = RuntimeContext.builder().userId("1").sessionId("webapp:site-9").build();

        service.releaseAndPersistSandbox(
                ctx, pinnedFs, sandbox, acquireResult, sandboxManager, sandboxContext, builderCtx, false);

        verify(pinnedFs).execute(any(), anyString(), anyInt());
        verify(sandboxManager).release(acquireResult);
        verify(sandboxManager).persistState(acquireResult, sandboxContext, builderCtx);
        verify(lease).close();
        verify(sandbox, never()).shutdown();
    }

    @Test
    void detectsDirectAndReactorWrappedInterruptedExceptions() {
        assertThat(WebBuilderServiceImpl.isInterruptedFailure(new InterruptedException("stop"))).isTrue();
        RuntimeException wrapped = Exceptions.propagate(new InterruptedException("timeout"));
        assertThat(WebBuilderServiceImpl.isInterruptedFailure(wrapped)).isTrue();
        assertThat(WebBuilderServiceImpl.isInterruptedFailure(new IllegalStateException("other"))).isFalse();
    }
}
