package com.mcc.webagent.agent.memory;

import io.agentscope.harness.agent.filesystem.remote.store.BaseStore;
import io.agentscope.harness.agent.filesystem.remote.store.StoreItem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * {@link BaseStore} wrapper that normalizes user-scoped long-term memory namespaces
 * ({@code ["agents", agentName, "users", userId, ...]}) to {@code "shared-user"} for
 * {@code MEMORY.md} and {@code memory/} so {@code chat} and {@code web-app} share
 * user-level long-term memory while keeping {@code AGENTS.md}, {@code tools.json},
 * {@code skills/}, and other users strictly isolated.
 */
public class SharedUserMemoryStore implements BaseStore {

    public static final String SHARED_AGENT_SEGMENT = "shared-user";

    private final BaseStore delegate;

    public SharedUserMemoryStore(BaseStore delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
    }

    @Override
    public StoreItem get(List<String> namespace, String key) {
        return delegate.get(normalize(namespace, key), key);
    }

    @Override
    public void put(List<String> namespace, String key, Map<String, Object> value) {
        delegate.put(normalize(namespace, key), key, value);
    }

    @Override
    public boolean putIfVersion(List<String> namespace, String key, Map<String, Object> value, long expectedVersion) {
        return delegate.putIfVersion(normalize(namespace, key), key, value, expectedVersion);
    }

    @Override
    public List<StoreItem> search(List<String> namespace, int limit, int offset) {
        if (isAgentSpecificRootNamespace(namespace)) {
            if (limit <= 0) {
                return List.of();
            }
            int safeOffset = Math.max(0, offset);
            long requestedEnd = (long) safeOffset + limit;
            int fetchLimit = (int) Math.min(requestedEnd, Integer.MAX_VALUE);
            int agentFetchLimit = (int) Math.min(requestedEnd + 2L, Integer.MAX_VALUE);

            List<StoreItem> merged = new ArrayList<>();
            for (StoreItem item : delegate.search(namespace, agentFetchLimit, 0)) {
                if (!isMemoryKey(item.key())) {
                    merged.add(item);
                }
            }
            List<String> sharedRootNamespace = toSharedNamespace(namespace);
            for (StoreItem item : delegate.search(sharedRootNamespace, fetchLimit, 0)) {
                if (isMemoryKey(item.key())) {
                    merged.add(item);
                }
            }
            merged.sort(Comparator.comparing(StoreItem::key, Comparator.nullsLast(String::compareTo)));

            if (safeOffset >= merged.size()) {
                return List.of();
            }
            int end = (int) Math.min(merged.size(), requestedEnd);
            return List.copyOf(merged.subList(safeOffset, end));
        }
        return delegate.search(normalize(namespace, null), limit, offset);
    }

    @Override
    public void delete(List<String> namespace, String key) {
        delegate.delete(normalize(namespace, key), key);
    }

    private static boolean isAgentSpecificRootNamespace(List<String> namespace) {
        return namespace != null
                && namespace.size() >= 5
                && "agents".equals(namespace.get(0))
                && !SHARED_AGENT_SEGMENT.equals(namespace.get(1))
                && "users".equals(namespace.get(2))
                && "root".equals(namespace.get(4));
    }

    private static boolean isMemoryKey(String key) {
        return "MEMORY.md".equals(key) || "/MEMORY.md".equals(key);
    }

    private static List<String> toSharedNamespace(List<String> namespace) {
        List<String> normalized = new ArrayList<>(namespace);
        normalized.set(1, SHARED_AGENT_SEGMENT);
        return List.copyOf(normalized);
    }

    static List<String> normalize(List<String> namespace, String key) {
        if (namespace == null || namespace.size() < 4) {
            return namespace;
        }
        if (!"agents".equals(namespace.get(0)) || !"users".equals(namespace.get(2))) {
            return namespace;
        }

        boolean shareable = namespace.size() == 4
                || "memory".equals(namespace.get(4))
                || ("root".equals(namespace.get(4))
                    && (key == null || isMemoryKey(key)));

        if (!shareable) {
            return namespace;
        }

        return toSharedNamespace(namespace);
    }
}
