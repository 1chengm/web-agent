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
    void initScriptBackfillsMissingSourceTaggerPluginForLegacyWorkspaces() {
        String script = VueTemplateInitializer.buildInitScript();
        assertThat(script)
                .contains("/opt/vue-starter/vite-plugin-wa-source-tagger.ts")
                .contains("/workspace/vite-plugin-wa-source-tagger.ts")
                .contains(VueTemplateInitializer.TAGGER_PRESENT_MARKER);
    }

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
    void ensureInitializedUploadsPatchedViteConfigForLegacyStandardWorkspace() {
        AbstractSandboxFilesystem fs = Mockito.mock(AbstractSandboxFilesystem.class);
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("webapp:site-1").build();

        ExecuteResponse execResp = Mockito.mock(ExecuteResponse.class);
        when(execResp.isSuccess()).thenReturn(true);
        when(execResp.output()).thenReturn(VueTemplateInitializer.TAGGER_PRESENT_MARKER);
        when(fs.execute(eq(ctx), anyString(), anyInt())).thenReturn(execResp);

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
        ReadResult readResult = Mockito.mock(ReadResult.class);
        when(readResult.isSuccess()).thenReturn(true);
        when(readResult.fileData()).thenReturn(fileData);
        when(fs.read(ctx, "vite.config.ts", 0, 0)).thenReturn(readResult);

        initializer.ensureInitialized(fs, ctx);

        ArgumentCaptor<List<Map.Entry<String, byte[]>>> uploadCaptor = ArgumentCaptor.forClass(List.class);
        verify(fs).uploadFiles(eq(ctx), uploadCaptor.capture());
        List<Map.Entry<String, byte[]>> uploaded = uploadCaptor.getValue();
        assertThat(uploaded).hasSize(1);
        assertThat(uploaded.get(0).getKey()).isEqualTo("vite.config.ts");
        String written = new String(uploaded.get(0).getValue(), StandardCharsets.UTF_8);
        assertThat(written).contains("plugins: [waSourceTaggerPlugin(), vue()]");
    }

    @Test
    void ensureInitializedSkipsUploadWhenViteConfigIsCustomized() {
        AbstractSandboxFilesystem fs = Mockito.mock(AbstractSandboxFilesystem.class);
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("webapp:site-2").build();

        ExecuteResponse execResp = Mockito.mock(ExecuteResponse.class);
        when(execResp.isSuccess()).thenReturn(true);
        when(execResp.output()).thenReturn(VueTemplateInitializer.TAGGER_PRESENT_MARKER);
        when(fs.execute(eq(ctx), anyString(), anyInt())).thenReturn(execResp);

        FileData fileData = Mockito.mock(FileData.class);
        when(fileData.content()).thenReturn("export default defineConfig({ plugins: [vue(), custom()] })");
        ReadResult readResult = Mockito.mock(ReadResult.class);
        when(readResult.isSuccess()).thenReturn(true);
        when(readResult.fileData()).thenReturn(fileData);
        when(fs.read(ctx, "vite.config.ts", 0, 0)).thenReturn(readResult);

        initializer.ensureInitialized(fs, ctx);

        verify(fs, never()).uploadFiles(any(), anyList());
    }

    @SuppressWarnings("unchecked")
    @Test
    void ensureInitializedUploadsEmbeddedStarterAndInstallsDepsOnOfficialAioSandbox() {
        AbstractSandboxFilesystem fs = Mockito.mock(AbstractSandboxFilesystem.class);
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("task:aio-1").build();

        ExecuteResponse probeResp = Mockito.mock(ExecuteResponse.class);
        when(probeResp.isSuccess()).thenReturn(true);
        when(probeResp.output()).thenReturn(VueTemplateInitializer.NEED_EMBEDDED_STARTER_MARKER);

        ExecuteResponse installResp = Mockito.mock(ExecuteResponse.class);
        when(installResp.isSuccess()).thenReturn(true);
        when(installResp.output()).thenReturn("ok");

        when(fs.execute(eq(ctx), anyString(), anyInt())).thenReturn(probeResp, installResp);
        when(fs.uploadFiles(eq(ctx), anyList())).thenReturn(List.of());

        initializer.ensureInitialized(fs, ctx);

        ArgumentCaptor<List<Map.Entry<String, byte[]>>> uploadCaptor = ArgumentCaptor.forClass(List.class);
        verify(fs).uploadFiles(eq(ctx), uploadCaptor.capture());
        List<String> paths = uploadCaptor.getValue().stream().map(Map.Entry::getKey).toList();
        assertThat(paths).contains("package.json", "vite.config.ts", "vite-plugin-wa-source-tagger.ts", "src/main.ts");
    }
}
