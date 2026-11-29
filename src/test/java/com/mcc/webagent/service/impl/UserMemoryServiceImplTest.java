package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.model.request.DeleteDailyMemoryRequest;
import com.mcc.webagent.model.request.UpdateUserMemoryRequest;
import com.mcc.webagent.model.vo.UserMemoryVO;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.remote.store.InMemoryStore;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

class UserMemoryServiceImplTest {

    @SuppressWarnings("unchecked")
    @Test
    void readsWritesClearsCoreMemoryAndManagesDailyFilesWithStrictUserIsolation(@TempDir Path agentDir) {
        SharedUserMemoryStore sharedStore = new SharedUserMemoryStore(new InMemoryStore());
        ObjectProvider<SharedUserMemoryStore> storeProvider = Mockito.mock(ObjectProvider.class);
        when(storeProvider.getIfAvailable()).thenReturn(sharedStore);
        UserMemoryServiceImpl service = new UserMemoryServiceImpl(storeProvider);

        // Simulate chat agent writing MEMORY.md and daily files for user 1 and user 2
        AbstractFilesystem chatFs = new RemoteFilesystemSpec(sharedStore)
                .isolationScope(IsolationScope.USER)
                .toFilesystem(agentDir, "chat", IsolationScope.USER.toNamespaceFactory());
        RuntimeContext u1 = RuntimeContext.builder().userId("1").sessionId("s-1").build();
        RuntimeContext u2 = RuntimeContext.builder().userId("2").sessionId("s-2").build();

        assertThat(chatFs.write(u1, "MEMORY.md", "- 偏好 Java 21 + Vue 3\n").isSuccess()).isTrue();
        assertThat(chatFs.write(u1, "memory/2026-11-27.md", "讨论了摄影网站设计").isSuccess()).isTrue();
        assertThat(chatFs.write(u1, "memory/2026-11-28.md", "偏好简洁编辑部风格").isSuccess()).isTrue();
        assertThat(chatFs.write(u2, "MEMORY.md", "- 用户2私密记忆").isSuccess()).isTrue();

        // Read user 1 memory: sees only user 1's MEMORY.md and newest-first daily files
        UserMemoryVO vo = service.getUserMemory(1L);
        assertThat(vo.getContent()).contains("Java 21");
        assertThat(vo.getDailyFiles()).extracting(UserMemoryVO.DailyMemoryItem::getFilename)
                .containsExactly("2026-11-28.md", "2026-11-27.md");

        // Update user 1 MEMORY.md -> immediately visible to Agent filesystem, isolated from user 2
        UpdateUserMemoryRequest updateReq = new UpdateUserMemoryRequest();
        updateReq.setContent("- 偏好简洁中文回复\n- 熟悉 Spring Boot 4");
        UserMemoryVO updated = service.updateUserMemory(1L, updateReq);
        assertThat(updated.getContent()).contains("Spring Boot 4");
        assertThat(chatFs.read(u1, "MEMORY.md", 0, 100).fileData().content()).contains("Spring Boot 4");
        assertThat(service.getUserMemory(2L).getContent()).contains("用户2私密记忆");

        // Delete one daily file and reject path traversal
        DeleteDailyMemoryRequest badReq = new DeleteDailyMemoryRequest();
        badReq.setFilename("../MEMORY.md");
        assertThatThrownBy(() -> service.deleteDailyMemory(1L, badReq))
                .isInstanceOf(BusinessException.class);

        DeleteDailyMemoryRequest delReq = new DeleteDailyMemoryRequest();
        delReq.setFilename("2026-11-27.md");
        UserMemoryVO afterDel = service.deleteDailyMemory(1L, delReq);
        assertThat(afterDel.getDailyFiles()).extracting(UserMemoryVO.DailyMemoryItem::getFilename)
                .containsExactly("2026-11-28.md");

        // Clear MEMORY.md by submitting blank text
        UpdateUserMemoryRequest clearReq = new UpdateUserMemoryRequest();
        clearReq.setContent("   ");
        UserMemoryVO cleared = service.updateUserMemory(1L, clearReq);
        assertThat(cleared.getContent()).isEmpty();
    }
}
