package com.mcc.webagent.agent.builder;

import com.mcc.webagent.agent.event.AgentEventMapper;
import io.agentscope.core.agent.AgentRun;
import io.agentscope.core.event.AgentEvent;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单轮构建上下文，通过 {@code RuntimeContext} 透传给 {@link BuildAndPreviewSiteTool}。
 *
 * @author mcc
 * @since 2026-11-24
 */
public class TurnBuildContext {

    private final Long userId;
    private final Long conversationId;
    private final Long turnId;
    private final Long siteId;
    private final AgentEventMapper eventMapper;
    private final AtomicBoolean stopRequested;
    private final AtomicReference<AgentRun<AgentEvent>> activeSubRun;

    public TurnBuildContext(
            Long userId,
            Long conversationId,
            Long turnId,
            Long siteId,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested,
            AtomicReference<AgentRun<AgentEvent>> activeSubRun) {
        this.userId = userId;
        this.conversationId = conversationId;
        this.turnId = turnId;
        this.siteId = siteId;
        this.eventMapper = eventMapper;
        this.stopRequested = stopRequested;
        this.activeSubRun = activeSubRun;
    }

    public Long getUserId() {
        return userId;
    }

    public Long getConversationId() {
        return conversationId;
    }

    public Long getTurnId() {
        return turnId;
    }

    public Long getSiteId() {
        return siteId;
    }

    public AgentEventMapper getEventMapper() {
        return eventMapper;
    }

    public boolean isStopRequested() {
        return stopRequested != null && stopRequested.get();
    }

    public void setActiveSubRun(AgentRun<AgentEvent> run) {
        if (activeSubRun != null) {
            activeSubRun.set(run);
        }
    }

    public void clearActiveSubRun(AgentRun<AgentEvent> run) {
        if (activeSubRun != null) {
            activeSubRun.compareAndSet(run, null);
        }
    }
}
