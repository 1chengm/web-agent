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

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * {@link TurnEventServiceImpl} 增量微批合并、控制帧屏障刷盘与定时器自动刷出单元测试。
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

        WebAgentProperties props = new WebAgentProperties();
        props.getTurn().setDeltaCoalesceMs(80L);

        service = new TurnEventServiceImpl(props, cacheService, scheduler);
    }

    @AfterEach
    void tearDown() {
        scheduler.shutdownNow();
    }

    @Test
    @SuppressWarnings("unchecked")
    void coalescesAdjacentDeltasAndFlushesStrictlyBeforeControlFrameOrSourceSwitch() {
        long turnId = 1001L;

        // 1. 连续同类型同来源 thinking_delta 合并
        service.publish(turnId, SseEventTypeEnum.THINKING_DELTA, new SseFramePayloads.TextFrame("main", "正在").toMap());
        service.publish(turnId, SseEventTypeEnum.THINKING_DELTA, new SseFramePayloads.TextFrame("main", "思考").toMap());
        // 2. 切换为 text_delta 时立即刷出上一批 thinking_delta
        service.publish(turnId, SseEventTypeEnum.TEXT_DELTA, new SseFramePayloads.TextFrame("main", "你好").toMap());
        service.publish(turnId, SseEventTypeEnum.TEXT_DELTA, new SseFramePayloads.TextFrame("main", "，世界").toMap());
        // 3. 遇到控制帧 turn_end 时立即刷出 text_delta，再写 turn_end（保证 seq 单调）
        int endSeq = service.publish(turnId, SseEventTypeEnum.TURN_END, new SseFramePayloads.TurnEnd(55L, "stop").toMap());
        service.completeTurn(turnId);

        assertThat(endSeq).isEqualTo(3);

        ArgumentCaptor<Map<String, String>> fieldsCaptor = ArgumentCaptor.forClass(Map.class);
        verify(cacheService, times(3)).streamAdd(anyString(), fieldsCaptor.capture(), anyLong(), any(Duration.class));

        List<Map<String, String>> records = fieldsCaptor.getAllValues();
        assertThat(records.get(0))
                .containsEntry("seq", "1")
                .containsEntry("type", "thinking_delta");
        assertThat(records.get(0).get("payload")).contains("正在思考");

        assertThat(records.get(1))
                .containsEntry("seq", "2")
                .containsEntry("type", "text_delta");
        assertThat(records.get(1).get("payload")).contains("你好，世界");

        assertThat(records.get(2))
                .containsEntry("seq", "3")
                .containsEntry("type", "turn_end");
    }

    @Test
    @SuppressWarnings("unchecked")
    void flushesBufferedDeltasAutomaticallyWhenWindowExpires() throws Exception {
        long turnId = 1002L;
        service.publish(turnId, SseEventTypeEnum.TEXT_DELTA, new SseFramePayloads.TextFrame("main", "A").toMap());
        service.publish(turnId, SseEventTypeEnum.TEXT_DELTA, new SseFramePayloads.TextFrame("main", "B").toMap());
        service.publish(turnId, SseEventTypeEnum.TEXT_DELTA, new SseFramePayloads.TextFrame("main", "C").toMap());

        // 等待超过 80ms 微批窗口，验证定时任务已将其合并为单条帧刷出
        TimeUnit.MILLISECONDS.sleep(200L);

        ArgumentCaptor<Map<String, String>> fieldsCaptor = ArgumentCaptor.forClass(Map.class);
        verify(cacheService, times(1)).streamAdd(anyString(), fieldsCaptor.capture(), anyLong(), any(Duration.class));
        assertThat(fieldsCaptor.getValue())
                .containsEntry("seq", "1")
                .containsEntry("type", "text_delta");
        assertThat(fieldsCaptor.getValue().get("payload")).contains("ABC");

        service.completeTurn(turnId);
    }
}
