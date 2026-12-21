package com.mcc.webagent.agent.builder;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileData;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VueTemplateInitializerTest {

    private final VueTemplateInitializer initializer = new VueTemplateInitializer();

    @Test
    void patchesStandardViteConfigIdempotentlyAndLeavesCustomConfigUntouched() {
        String standard = """
                import { defineConfig } from 'vite'
                import vue from '@vitejs/plugin-vue'

                export default defineConfig({
                  base: './',
                  plugins: [ vue() , ],
                })
                """;
        Optional<String> patched = VueTemplateInitializer.patchStandardViteConfig(standard);
        assertThat(patched).isPresent();
        assertThat(patched.get())
                .contains("import { waSourceTaggerPlugin } from './vite-plugin-wa-source-tagger'")
                .contains("plugins: [waSourceTaggerPlugin(), vue()]");

        // 幂等校验：二次调用不再重复修改
        assertThat(VueTemplateInitializer.patchStandardViteConfig(patched.get())).isEmpty();

        // 自定义插件配置保持不动
        String custom = """
                import { defineConfig } from 'vite'
                import vue from '@vitejs/plugin-vue'
                import svgLoader from 'vite-svg-loader'

                export default defineConfig({
                  base: './',
                  plugins: [vue(), svgLoader()],
                })
                """;
        assertThat(VueTemplateInitializer.patchStandardViteConfig(custom)).isEmpty();
    }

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

    @SuppressWarnings("unchecked")
    @Test
    void ensureInitializedBackfillsTaggerAndPatchesStandardViteConfigForLegacyWorkspace() {
        AbstractSandboxFilesystem fs = Mockito.mock(AbstractSandboxFilesystem.class);
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("webapp:site-1").build();

        ReadResult exists = Mockito.mock(ReadResult.class);
        when(exists.isSuccess()).thenReturn(true);
        ReadResult missing = Mockito.mock(ReadResult.class);
        when(missing.isSuccess()).thenReturn(false);

        when(fs.read(ctx, "package.json", 0, 1)).thenReturn(exists);
        when(fs.read(ctx, VueTemplateInitializer.TAGGER_PLUGIN_FILE, 0, 1)).thenReturn(missing);

        String legacyViteConfig = """
                import { defineConfig } from 'vite'
                import vue from '@vitejs/plugin-vue'

                export default defineConfig({
                  base: './',
                  plugins: [vue()],
                })
                """;
        FileData fileData = Mockito.mock(FileData.class);
        when(fileData.content()).thenReturn(legacyViteConfig);
        ReadResult viteRead = Mockito.mock(ReadResult.class);
        when(viteRead.isSuccess()).thenReturn(true);
        when(viteRead.fileData()).thenReturn(fileData);
        when(fs.read(ctx, "vite.config.ts", 0, 0)).thenReturn(viteRead);

        ExecuteResponse installResp = Mockito.mock(ExecuteResponse.class);
        when(installResp.isSuccess()).thenReturn(true);
        when(fs.execute(eq(ctx), anyString(), anyInt())).thenReturn(installResp);

        initializer.ensureInitialized(fs, ctx);

        ArgumentCaptor<List<Map.Entry<String, byte[]>>> uploadCaptor = ArgumentCaptor.forClass(List.class);
        verify(fs, Mockito.times(2)).uploadFiles(eq(ctx), uploadCaptor.capture());
        assertThat(uploadCaptor.getAllValues().get(0)).hasSize(1);
        assertThat(uploadCaptor.getAllValues().get(0).get(0).getKey())
                .isEqualTo(VueTemplateInitializer.TAGGER_PLUGIN_FILE);
        assertThat(uploadCaptor.getAllValues().get(1)).hasSize(1);
        assertThat(uploadCaptor.getAllValues().get(1).get(0).getKey()).isEqualTo("vite.config.ts");
        String written = new String(uploadCaptor.getAllValues().get(1).get(0).getValue(), StandardCharsets.UTF_8);
        assertThat(written).contains("plugins: [waSourceTaggerPlugin(), vue()]");
    }

    @Test
    void ensureInitializedSkipsUploadWhenLegacyWorkspaceHasTaggerAndCustomViteConfig() {
        AbstractSandboxFilesystem fs = Mockito.mock(AbstractSandboxFilesystem.class);
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("webapp:site-2").build();

        ReadResult exists = Mockito.mock(ReadResult.class);
        when(exists.isSuccess()).thenReturn(true);
        when(fs.read(ctx, "package.json", 0, 1)).thenReturn(exists);
        when(fs.read(ctx, VueTemplateInitializer.TAGGER_PLUGIN_FILE, 0, 1)).thenReturn(exists);

        FileData fileData = Mockito.mock(FileData.class);
        when(fileData.content()).thenReturn("export default defineConfig({ plugins: [vue(), custom()] })");
        ReadResult viteRead = Mockito.mock(ReadResult.class);
        when(viteRead.isSuccess()).thenReturn(true);
        when(viteRead.fileData()).thenReturn(fileData);
        when(fs.read(ctx, "vite.config.ts", 0, 0)).thenReturn(viteRead);

        ExecuteResponse installResp = Mockito.mock(ExecuteResponse.class);
        when(installResp.isSuccess()).thenReturn(true);
        when(fs.execute(eq(ctx), anyString(), anyInt())).thenReturn(installResp);

        initializer.ensureInitialized(fs, ctx);

        verify(fs, never()).uploadFiles(any(), anyList());
    }
}
