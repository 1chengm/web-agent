package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.mapper.ChannelTaskEventMapper;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * {@link ChannelTaskEventManager} 单元测试：验证事件写入与截断、异常降级不中断主流程、
 * 以及查询结果按时间正序翻转。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class ChannelTaskEventManagerTest {

    private ChannelTaskEventMapper eventMapper;
    private ChannelTaskEventManager manager;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ChannelTaskEventPO.class);
    }

    @BeforeEach
    void setUp() {
        eventMapper = mock(ChannelTaskEventMapper.class);
        manager = new ChannelTaskEventManager(eventMapper);
    }

    @Test
    void insertEventForTaskNormalizesTruncatesAndSwallowsDbErrors() {
        ChannelTaskPO task = new ChannelTaskPO();
        task.setId(101L);
        task.setTaskSeq(1);
        task.setChannelType("feishu");
        task.setAppId("cli_1");
        task.setChatScope("dm");
        task.setExternalChatId("ou_alice");
        task.setMode(AgentModeEnum.PPT.getCode());

        String longSummary = "收到指令：\n" + "内容".repeat(160);
        manager.insertEventForTask(task, ChannelTaskEventTypeEnum.CONTINUED, "Alice\nDM", longSummary);

        ArgumentCaptor<ChannelTaskEventPO> captor = ArgumentCaptor.forClass(ChannelTaskEventPO.class);
        verify(eventMapper).insert(captor.capture());
        ChannelTaskEventPO saved = captor.getValue();
        assertEquals(101L, saved.getTaskId());
        assertEquals(1, saved.getTaskSeq());
        assertEquals("CONTINUED", saved.getEventType());
        assertEquals("Alice DM", saved.getActorLabel());
        assertFalse(saved.getSummary().contains("\n"));
        assertTrue(saved.getSummary().length() <= 240);

        // 写库异常时必须静默降级，不得抛出中断主流程
        doThrow(new RuntimeException("db timeout")).when(eventMapper).insert(any(ChannelTaskEventPO.class));
        assertDoesNotThrow(() -> manager.insertEventForTask(task, ChannelTaskEventTypeEnum.PPT_READY, "", "完成"));
    }

    @Test
    void listRecentWindowAndTaskEventsReturnChronologicalOrderAndShortCircuitEmpty() {
        ChannelTaskWindowParam window = ChannelTaskWindowParam.of("feishu", "cli_1", "dm", "ou_alice");
        assertTrue(manager.listRecentWindowEvents(window, List.of(), 8).isEmpty());
        verifyNoInteractions(eventMapper);

        ChannelTaskEventPO newer = new ChannelTaskEventPO();
        newer.setId(2L);
        newer.setSummary("新事件");
        ChannelTaskEventPO older = new ChannelTaskEventPO();
        older.setId(1L);
        older.setSummary("旧事件");

        // DB 按 DESC 返回 [newer, older]，Manager 应翻转为时间正序 [older, newer]
        when(eventMapper.selectList(any())).thenReturn(List.of(newer, older));

        List<ChannelTaskEventPO> windowEvents = manager.listRecentWindowEvents(window, List.of(101L), 8);
        assertEquals(2, windowEvents.size());
        assertEquals(1L, windowEvents.get(0).getId());
        assertEquals(2L, windowEvents.get(1).getId());

        List<ChannelTaskEventPO> taskEvents = manager.listRecentTaskEvents(101L, 6);
        assertEquals(2, taskEvents.size());
        assertEquals(1L, taskEvents.get(0).getId());
        assertEquals(2L, taskEvents.get(1).getId());
    }
}
