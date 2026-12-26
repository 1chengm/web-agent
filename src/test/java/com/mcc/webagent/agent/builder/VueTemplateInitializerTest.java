package com.mcc.webagent.agent.builder;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link VueTemplateInitializer} 单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class VueTemplateInitializerTest {

    private final VueTemplateInitializer initializer = new VueTemplateInitializer();

    @SuppressWarnings("unchecked")
    @Test
    void ensureInitializedUploadsClasspathStarterAndInstallsDepsForFreshWorkspace() {
        AbstractSandboxFilesystem fs = Mockito.mock(AbstractSandboxFilesystem.class);
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("task:fresh-1").build();

        ReadResult missing = Mockito.mock(ReadResult.class);
        when(missing.isSuccess()).thenReturn(false);
        when(fs.read(ctx, "package.json", 0, 1)).thenReturn(missing);
        when(fs.uploadFiles(eq(ctx), anyList())).thenReturn(List.of());

        ExecuteResponse installResp = Mockito.mock(ExecuteResponse.class);
        when(installResp.isSuccess()).thenReturn(true);
        when(fs.execute(eq(ctx), eq(VueTemplateInitializer.INSTALL_DEPS_SCRIPT), anyInt())).thenReturn(installResp);

        initializer.ensureInitialized(fs, ctx);

        ArgumentCaptor<List<Map.Entry<String, byte[]>>> uploadCaptor = ArgumentCaptor.forClass(List.class);
        verify(fs).uploadFiles(eq(ctx), uploadCaptor.capture());
        List<String> paths = uploadCaptor.getValue().stream().map(Map.Entry::getKey).toList();
        assertThat(paths).contains("package.json", "vite.config.ts", "vite-plugin-wa-source-tagger.ts", "src/main.ts");
        verify(fs).execute(eq(ctx), eq(VueTemplateInitializer.INSTALL_DEPS_SCRIPT), anyInt());
    }

    @Test
    void ensureInitializedSkipsStarterUploadWhenPackageJsonExists() {
        AbstractSandboxFilesystem fs = Mockito.mock(AbstractSandboxFilesystem.class);
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("task:existing-1").build();

        ReadResult exists = Mockito.mock(ReadResult.class);
        when(exists.isSuccess()).thenReturn(true);
        when(fs.read(ctx, "package.json", 0, 1)).thenReturn(exists);

        ExecuteResponse installResp = Mockito.mock(ExecuteResponse.class);
        when(installResp.isSuccess()).thenReturn(true);
        when(fs.execute(eq(ctx), eq(VueTemplateInitializer.INSTALL_DEPS_SCRIPT), anyInt())).thenReturn(installResp);

        initializer.ensureInitialized(fs, ctx);

        verify(fs, never()).uploadFiles(any(), anyList());
        verify(fs).execute(eq(ctx), eq(VueTemplateInitializer.INSTALL_DEPS_SCRIPT), anyInt());
    }
}
