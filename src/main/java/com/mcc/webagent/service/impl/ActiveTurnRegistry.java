package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.context.TurnExecutionHandle;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 内存中正在执行的轮次运行态注册表（包级协作者）：
 * 统一托管 {@code turnId -> ActiveTurnState} 与 {@code conversationId -> turnId} 双向索引，
 * 处理并发中断句柄延迟绑定与幂等终态收敛。
 *
 * @author web-agent
 * @since 2026-12-06
 */
final class ActiveTurnRegistry {

    static final class ActiveTurnState {
        final AtomicBoolean stopRequested = new AtomicBoolean(false);
        final AtomicBoolean finalized = new AtomicBoolean(false);
        final AtomicReference<TurnExecutionHandle> handleRef = new AtomicReference<>();

        void bindHandle(TurnExecutionHandle handle) {
            handleRef.set(handle);
            if (stopRequested.get() && handle != null) {
                handle.interrupt();
            }
        }

        void requestStop() {
            stopRequested.set(true);
            TurnExecutionHandle handle = handleRef.get();
            if (handle != null) {
                handle.interrupt();
            }
        }
    }

    private final Map<Long, ActiveTurnState> byTurnId = new ConcurrentHashMap<>(32);
    private final Map<Long, Long> turnIdByConversation = new ConcurrentHashMap<>(32);

    ActiveTurnState register(Long conversationId, Long turnId) {
        ActiveTurnState state = new ActiveTurnState();
        byTurnId.put(turnId, state);
        turnIdByConversation.put(conversationId, turnId);
        return state;
    }

    ActiveTurnState find(Long turnId) {
        return turnId != null ? byTurnId.get(turnId) : null;
    }

    boolean isActive(Long turnId) {
        return turnId != null && byTurnId.containsKey(turnId);
    }

    Long findActiveTurnId(Long conversationId) {
        return conversationId != null ? turnIdByConversation.get(conversationId) : null;
    }

    void remove(Long conversationId, Long turnId) {
        if (turnId != null) {
            byTurnId.remove(turnId);
        }
        if (conversationId != null && turnId != null) {
            turnIdByConversation.remove(conversationId, turnId);
        }
    }
}
