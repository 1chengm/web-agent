package com.mcc.webagent.agent.memory;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.model.LsResult;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.model.WriteResult;
import io.agentscope.harness.agent.filesystem.remote.store.InMemoryStore;
import io.agentscope.harness.agent.filesystem.remote.store.StoreItem;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SharedUserMemoryStoreTest {

    @Test
    void sharedMemoryMdAcrossAgents(@TempDir Path chatDir, @TempDir Path webAppDir) {
        InMemoryStore backing = new InMemoryStore();
        SharedUserMemoryStore sharedStore = new SharedUserMemoryStore(backing);

        AbstractFilesystem chatFs = new RemoteFilesystemSpec(sharedStore)
                .isolationScope(IsolationScope.USER)
                .toFilesystem(chatDir, "chat", IsolationScope.USER.toNamespaceFactory());
        AbstractFilesystem webAppFs = new RemoteFilesystemSpec(sharedStore)
                .isolationScope(IsolationScope.USER)
                .toFilesystem(webAppDir, "web-app", IsolationScope.USER.toNamespaceFactory());

        RuntimeContext chatCtx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        RuntimeContext webAppCtx = RuntimeContext.builder().userId("u1").sessionId("s2").build();

        WriteResult write = chatFs.write(chatCtx, "MEMORY.md", "User prefers dark roast coffee.");
        assertThat(write.isSuccess()).isTrue();

        ReadResult read = webAppFs.read(webAppCtx, "MEMORY.md", 0, 100);
        assertThat(read.isSuccess()).isTrue();
        assertThat(read.fileData().content()).contains("User prefers dark roast coffee.");
    }

    @Test
    void sharedDailyMemoryDirectoryAndSearch(@TempDir Path chatDir, @TempDir Path webAppDir) {
        InMemoryStore backing = new InMemoryStore();
        SharedUserMemoryStore sharedStore = new SharedUserMemoryStore(backing);

        AbstractFilesystem chatFs = new RemoteFilesystemSpec(sharedStore)
                .isolationScope(IsolationScope.USER)
                .toFilesystem(chatDir, "chat", IsolationScope.USER.toNamespaceFactory());
        AbstractFilesystem webAppFs = new RemoteFilesystemSpec(sharedStore)
                .isolationScope(IsolationScope.USER)
                .toFilesystem(webAppDir, "web-app", IsolationScope.USER.toNamespaceFactory());

        RuntimeContext chatCtx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        RuntimeContext webAppCtx = RuntimeContext.builder().userId("u1").sessionId("s2").build();

        WriteResult write = chatFs.write(chatCtx, "memory/2026-11-22.md", "Prefers minimalist Scandinavian UI.");
        assertThat(write.isSuccess()).isTrue();

        LsResult ls = webAppFs.ls(webAppCtx, "memory");
        assertThat(ls.isSuccess()).isTrue();
        assertThat(ls.entries()).anyMatch(info -> info.path().endsWith("2026-11-22.md"));

        ReadResult read = webAppFs.read(webAppCtx, "memory/2026-11-22.md", 0, 100);
        assertThat(read.isSuccess()).isTrue();
        assertThat(read.fileData().content()).contains("minimalist Scandinavian UI");
    }

    @Test
    void isolatesNonMemoryFilesAndOtherUsers(@TempDir Path chatDir, @TempDir Path webAppDir) {
        InMemoryStore backing = new InMemoryStore();
        SharedUserMemoryStore sharedStore = new SharedUserMemoryStore(backing);

        AbstractFilesystem chatFs = new RemoteFilesystemSpec(sharedStore)
                .isolationScope(IsolationScope.USER)
                .toFilesystem(chatDir, "chat", IsolationScope.USER.toNamespaceFactory());
        AbstractFilesystem webAppFs = new RemoteFilesystemSpec(sharedStore)
                .isolationScope(IsolationScope.USER)
                .toFilesystem(webAppDir, "web-app", IsolationScope.USER.toNamespaceFactory());

        RuntimeContext u1Chat = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        RuntimeContext u1WebApp = RuntimeContext.builder().userId("u1").sessionId("s2").build();
        RuntimeContext u2WebApp = RuntimeContext.builder().userId("u2").sessionId("s3").build();

        assertThat(chatFs.write(u1Chat, "AGENTS.md", "chat-only instructions").isSuccess()).isTrue();
        assertThat(chatFs.write(u1Chat, "MEMORY.md", "u1-secret-preference").isSuccess()).isTrue();

        ReadResult agentsInWebApp = webAppFs.read(u1WebApp, "AGENTS.md", 0, 100);
        assertThat(agentsInWebApp.isSuccess()).isFalse();

        ReadResult memoryInOtherUser = webAppFs.read(u2WebApp, "MEMORY.md", 0, 100);
        assertThat(memoryInOtherUser.isSuccess()).isFalse();
    }

    @Test
    void preservesPutIfVersionCas() {
        InMemoryStore backing = new InMemoryStore();
        SharedUserMemoryStore sharedStore = new SharedUserMemoryStore(backing);

        List<String> chatNs = List.of("agents", "chat", "users", "u1", "root");
        List<String> webAppNs = List.of("agents", "web-app", "users", "u1", "root");

        sharedStore.put(chatNs, "/MEMORY.md", Map.of("content", "v1"));
        long currentVersion = sharedStore.get(webAppNs, "/MEMORY.md").version();

        boolean staleOk = sharedStore.putIfVersion(
                webAppNs, "/MEMORY.md", Map.of("content", "stale"), currentVersion + 99);
        assertThat(staleOk).isFalse();

        boolean validOk = sharedStore.putIfVersion(
                webAppNs, "/MEMORY.md", Map.of("content", "v2"), currentVersion);
        assertThat(validOk).isTrue();
        assertThat(sharedStore.get(chatNs, "/MEMORY.md").value()).containsEntry("content", "v2");
    }

    @Test
    void searchOnRootMergesSharedMemoryAndAgentSpecificFilesWithoutLeakingAcrossAgents() {
        InMemoryStore backing = new InMemoryStore();
        SharedUserMemoryStore sharedStore = new SharedUserMemoryStore(backing);

        List<String> agentANs = List.of("agents", "agentA", "users", "u1", "root");
        List<String> agentBNs = List.of("agents", "agentB", "users", "u1", "root");

        sharedStore.put(agentANs, "/AGENTS.md", Map.of("content", "agentA instructions"));
        sharedStore.put(agentANs, "/tools.json", Map.of("content", "{}"));
        sharedStore.put(agentANs, "/MEMORY.md", Map.of("content", "shared memory"));
        sharedStore.put(agentBNs, "/AGENTS.md", Map.of("content", "agentB instructions"));

        List<StoreItem> agentARoot = sharedStore.search(agentANs, 10, 0);
        assertThat(agentARoot).extracting(StoreItem::key)
                .containsExactly("/AGENTS.md", "/MEMORY.md", "/tools.json");

        List<StoreItem> agentBRoot = sharedStore.search(agentBNs, 10, 0);
        assertThat(agentBRoot).extracting(StoreItem::key)
                .containsExactly("/AGENTS.md", "/MEMORY.md");
        assertThat(agentBRoot).filteredOn(item -> "/AGENTS.md".equals(item.key()))
                .singleElement()
                .satisfies(item -> assertThat(item.value()).containsEntry("content", "agentB instructions"));

        List<StoreItem> paged = sharedStore.search(agentANs, 1, 1);
        assertThat(paged).extracting(StoreItem::key).containsExactly("/MEMORY.md");
    }
}
