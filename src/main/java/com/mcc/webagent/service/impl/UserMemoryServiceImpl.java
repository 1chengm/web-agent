package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.SharedUserMemoryStore;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.model.request.DeleteDailyMemoryRequest;
import com.mcc.webagent.model.request.UpdateUserMemoryRequest;
import com.mcc.webagent.model.vo.UserMemoryVO;
import com.mcc.webagent.service.UserMemoryService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.model.FileData;
import io.agentscope.harness.agent.filesystem.model.FileInfo;
import io.agentscope.harness.agent.filesystem.model.LsResult;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.model.WriteResult;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * {@link UserMemoryService} 默认实现：通过 AgentScope 官方 {@link RemoteFilesystemSpec}
 * 直连跨模式共享的 {@link SharedUserMemoryStore}（{@code IsolationScope.USER}），
 * 保障用户在个人主页手工编辑的 {@code MEMORY.md} 及删除的按日归档记忆与各模式 Agent 100% 实时同步。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Service
public class UserMemoryServiceImpl implements UserMemoryService {

    private static final Logger logger = LoggerFactory.getLogger(UserMemoryServiceImpl.class);

    public static final int MAX_MEMORY_CHARS = 32_768;
    private static final int MAX_DAILY_FILES = 30;
    private static final int READ_MAX_LINES = 4_000;
    private static final String MEMORY_MD = "MEMORY.md";
    private static final String MEMORY_DIR = "memory";
    private static final Pattern DAILY_FILENAME_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}\\.md$");

    private final ObjectProvider<SharedUserMemoryStore> sharedMemoryStoreProvider;
    private final SharedUserMemoryStore directStore;
    private volatile AbstractFilesystem cachedFilesystem;

    @Autowired
    public UserMemoryServiceImpl(ObjectProvider<SharedUserMemoryStore> sharedMemoryStoreProvider) {
        this.sharedMemoryStoreProvider = sharedMemoryStoreProvider;
        this.directStore = null;
    }

    public UserMemoryServiceImpl(SharedUserMemoryStore directStore) {
        this.sharedMemoryStoreProvider = null;
        this.directStore = directStore;
    }

    @Override
    public UserMemoryVO getUserMemory(Long userId) {
        requireUserId(userId);
        SharedUserMemoryStore store = resolveStore();
        if (store == null) {
            return new UserMemoryVO("", MAX_MEMORY_CHARS, null, List.of());
        }
        AbstractFilesystem fs = getOrCreateFilesystem(store);
        RuntimeContext ctx = buildUserContext(userId);

        String content = "";
        String updatedAt = null;
        ReadResult mainRead = fs.read(ctx, MEMORY_MD, 0, READ_MAX_LINES);
        if (mainRead != null && mainRead.isSuccess() && mainRead.fileData() != null) {
            FileData data = mainRead.fileData();
            content = data.content() != null ? data.content() : "";
            updatedAt = data.modifiedAt() != null ? data.modifiedAt() : data.createdAt();
        }

        List<UserMemoryVO.DailyMemoryItem> dailyItems = readDailyFiles(fs, ctx);
        return new UserMemoryVO(content, MAX_MEMORY_CHARS, updatedAt, dailyItems);
    }

    @Override
    public UserMemoryVO updateUserMemory(Long userId, UpdateUserMemoryRequest request) {
        requireUserId(userId);
        if (request == null || request.getContent() == null) {
            throw BusinessException.badRequest("记忆内容不能为空字段");
        }
        String normalized = request.getContent().replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.length() > MAX_MEMORY_CHARS) {
            throw BusinessException.badRequest("长期记忆内容不能超过 " + MAX_MEMORY_CHARS + " 字");
        }

        SharedUserMemoryStore store = requireStore();
        List<String> rootNs = List.of(
                "agents", SharedUserMemoryStore.SHARED_AGENT_SEGMENT,
                "users", String.valueOf(userId), "root");
        if (normalized.trim().isEmpty()) {
            store.delete(rootNs, "/" + MEMORY_MD);
            store.delete(rootNs, MEMORY_MD);
            logger.info("用户已清空核心长期记忆 MEMORY.md，userId={}", userId);
        } else {
            String nowIso = Instant.now().toString();
            String createdAt = nowIso;
            var existingItem = store.get(rootNs, "/" + MEMORY_MD);
            if (existingItem != null && existingItem.value() != null
                    && existingItem.value().get("created_at") != null) {
                createdAt = String.valueOf(existingItem.value().get("created_at"));
            }
            Map<String, Object> fileValue = new LinkedHashMap<>(4);
            fileValue.put("content", normalized);
            fileValue.put("encoding", "utf-8");
            fileValue.put("created_at", createdAt);
            fileValue.put("modified_at", nowIso);
            store.put(rootNs, "/" + MEMORY_MD, fileValue);
            logger.info("用户已更新核心长期记忆 MEMORY.md，userId={}, chars={}", userId, normalized.length());
        }
        return getUserMemory(userId);
    }

    @Override
    public UserMemoryVO deleteDailyMemory(Long userId, DeleteDailyMemoryRequest request) {
        requireUserId(userId);
        String filename = request != null && request.getFilename() != null
                ? request.getFilename().trim()
                : "";
        if (!DAILY_FILENAME_PATTERN.matcher(filename).matches()) {
            throw BusinessException.badRequest("仅支持删除 YYYY-MM-DD.md 格式的按日记忆文件");
        }

        SharedUserMemoryStore store = requireStore();
        List<String> memNs = List.of(
                "agents", SharedUserMemoryStore.SHARED_AGENT_SEGMENT,
                "users", String.valueOf(userId), MEMORY_DIR);
        store.delete(memNs, "/" + filename);
        store.delete(memNs, filename);

        List<String> rootNs = List.of(
                "agents", SharedUserMemoryStore.SHARED_AGENT_SEGMENT,
                "users", String.valueOf(userId), "root");
        store.delete(rootNs, "/" + MEMORY_DIR + "/" + filename);
        store.delete(rootNs, MEMORY_DIR + "/" + filename);
        logger.info("用户已删除按日归档记忆，userId={}, filename={}", userId, filename);
        return getUserMemory(userId);
    }

    private List<UserMemoryVO.DailyMemoryItem> readDailyFiles(AbstractFilesystem fs, RuntimeContext ctx) {
        LsResult ls = fs.ls(ctx, MEMORY_DIR);
        if (ls == null || !ls.isSuccess() || ls.entries() == null || ls.entries().isEmpty()) {
            return List.of();
        }
        List<String> filenames = new ArrayList<>();
        for (FileInfo info : ls.entries()) {
            if (info == null || info.path() == null) {
                continue;
            }
            String path = info.path().trim();
            String base = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
            if (DAILY_FILENAME_PATTERN.matcher(base).matches() && !filenames.contains(base)) {
                filenames.add(base);
            }
        }
        filenames.sort(Comparator.reverseOrder());

        List<UserMemoryVO.DailyMemoryItem> result = new ArrayList<>(Math.min(filenames.size(), MAX_DAILY_FILES));
        for (String name : filenames) {
            if (result.size() >= MAX_DAILY_FILES) {
                break;
            }
            ReadResult rr = fs.read(ctx, MEMORY_DIR + "/" + name, 0, READ_MAX_LINES);
            if (rr != null && rr.isSuccess() && rr.fileData() != null) {
                FileData fd = rr.fileData();
                String text = fd.content() != null ? fd.content() : "";
                String ts = fd.modifiedAt() != null ? fd.modifiedAt() : fd.createdAt();
                String dateLabel = name.substring(0, name.length() - 3);
                result.add(new UserMemoryVO.DailyMemoryItem(name, dateLabel, text, ts));
            }
        }
        return result;
    }

    private SharedUserMemoryStore resolveStore() {
        if (directStore != null) {
            return directStore;
        }
        return sharedMemoryStoreProvider != null ? sharedMemoryStoreProvider.getIfAvailable() : null;
    }

    private SharedUserMemoryStore requireStore() {
        SharedUserMemoryStore store = resolveStore();
        if (store == null) {
            throw BusinessException.badRequest("长期记忆存储服务暂不可用");
        }
        return store;
    }

    private AbstractFilesystem getOrCreateFilesystem(SharedUserMemoryStore store) {
        AbstractFilesystem existing = cachedFilesystem;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            if (cachedFilesystem != null) {
                return cachedFilesystem;
            }
            Path dir = Path.of(System.getProperty("java.io.tmpdir"), "web-agent-workspaces", "shared-memory-editor");
            try {
                Files.createDirectories(dir);
            } catch (Exception ignored) {
                // 仅作为虚拟挂载锚点目录，忽略创建异常
            }
            cachedFilesystem = new RemoteFilesystemSpec(store)
                    .isolationScope(IsolationScope.USER)
                    .toFilesystem(dir, SharedUserMemoryStore.SHARED_AGENT_SEGMENT, IsolationScope.USER.toNamespaceFactory());
            return cachedFilesystem;
        }
    }

    private static RuntimeContext buildUserContext(Long userId) {
        return RuntimeContext.builder()
                .userId(String.valueOf(userId))
                .sessionId("profile-memory-" + userId)
                .build();
    }

    private static void requireUserId(Long userId) {
        if (userId == null || userId <= 0L) {
            throw BusinessException.unauthorized("Unauthorized");
        }
    }
}
