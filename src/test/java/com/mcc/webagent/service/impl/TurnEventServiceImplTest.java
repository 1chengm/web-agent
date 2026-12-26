package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.event.SseFramePayloads;
import com.mcc.webagent.cache.CacheService;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TurnEventServiceImpl} 单元测试：验证事件写入 Redis Stream、序号递增与断线补帧订阅。
 *
 * @author mcc
 * @since 2026-12-01
 */
class TurnEventServiceImplTest {

    private ScheduledExecutorService scheduler;
    private CacheService cacheService;
    private TurnEventServiceImpl service;

    @BeforeEach
    void setUp() {
        scheduler = Executors.newSingleThreadScheduledExecutor();
        cacheService = Mockito.mock(CacheService.class);
        service = new TurnEventServiceImpl(new WebAgentProperties(), cacheService, scheduler);
    }

    @AfterEach
    void tearDown() {
        scheduler.shutdownNow();
    }

    @Test
    @SuppressWarnings("unchecked")
    void publishesEventsDirectlyInMonotonicSeqOrder() {
        long turnId = 1001L;

        int seq1 = service.publish(turnId, SseEventTypeEnum.THINKING_DELTA, new SseFramePayloads.TextFrame("main", "思考中"));
        int seq2 = service.publish(turnId, SseEventTypeEnum.TEXT_DELTA, new SseFramePayloads.TextFrame("main", "你好"));
        int seq3 = service.publish(turnId, SseEventTypeEnum.TURN_END, new SseFramePayloads.TurnEnd(55L, "stop"));
        service.completeTurn(turnId);

        assertThat(List.of(seq1, seq2, seq3)).containsExactly(1, 2, 3);

        ArgumentCaptor<Map<String, String>> fieldsCaptor = ArgumentCaptor.forClass(Map.class);
        verify(cacheService, times(3)).streamAdd(anyString(), fieldsCaptor.capture(), anyLong(), any(Duration.class));

        List<Map<String, String>> records = fieldsCaptor.getAllValues();
        assertThat(records.get(0)).containsEntry("seq", "1").containsEntry("type", "thinking_delta");
        assertThat(records.get(1)).containsEntry("seq", "2").containsEntry("type", "text_delta");
        assertThat(records.get(2)).containsEntry("seq", "3").containsEntry("type", "turn_end");
    }

    @Test
    void replaysMissedFramesFromRedisStreamOnReconnectAndContinuesLivePush() {
        long turnId = 1002L;
        when(cacheService.streamRange(anyString())).thenReturn(List.of(
                Map.of("seq", "1", "type", "text_delta", "payload", "{\"source\":\"main\",\"text\":\"old\"}"),
                Map.of("seq", "2", "type", "text_delta", "payload", "{\"source\":\"main\",\"text\":\"missed\"}")
        ));

        SseEmitter liveEmitter = service.subscribe(turnId, 1, false);
        assertThat(liveEmitter).isNotNull();

        int nextSeq = service.publish(turnId, SseEventTypeEnum.TEXT_DELTA, new SseFramePayloads.TextFrame("main", "live"));
        assertThat(nextSeq).isEqualTo(1);

        SseEmitter terminalEmitter = service.subscribe(turnId, 1, true);
        assertThat(terminalEmitter).isNotNull();

        service.completeTurn(turnId);
    }
}
