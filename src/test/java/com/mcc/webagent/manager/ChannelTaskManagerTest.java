package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.mapper.ChannelTaskMapper;
import com.mcc.webagent.model.param.ChannelTaskCreateParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ChannelTaskManager} 单元测试：覆盖窗口内递增 {@code task_seq} 分配、并发唯一键冲突重试、
 * 活跃任务查询、精准按编号/会话查询、局部进度更新与批量归档。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class ChannelTaskManagerTest {

    private ChannelTaskMapper taskMapper;
    private ChannelTaskManager manager;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ChannelTaskPO.class);
    }

    @BeforeEach
    void setUp() {
        taskMapper = mock(ChannelTaskMapper.class);
        manager = new ChannelTaskManager(taskMapper);
    }

    @Test
    @SuppressWarnings("unchecked")
    void insertTaskShouldAllocateFirstSeqAndNextSeqWithDuplicateKeyRetry() {
        // 首次建任务分配 taskSeq = 1
        when(taskMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
        when(taskMapper.insert(any(ChannelTaskPO.class))).thenReturn(1);

        ChannelTaskPO first = manager.insertTask(ChannelTaskCreateParam.builder()
                .channelType("qq_bot")
                .appId("app1")
                .chatScope("group")
                .externalChatId("grp9")
                .ownerUserId(900L)
                .creatorExternalUid("m_alice")
                .creatorLabel("产品Alice")
                .mode(AgentModeEnum.PPT.getCode())
                .conversationId(500L)
                .title("云南手冲咖啡发布会")
                .status(ChannelTaskStatusEnum.RUNNING.getCode())
                .lastTrunkMsgId(60L)
                .build());
        assertEquals(1, first.getTaskSeq());
        assertEquals(Boolean.FALSE, first.getArchived());
        assertEquals(60L, first.getLastTrunkMsgId());

        // 已有 seq=2 且首次插入撞唯一键冲突，重试后成功分配 seq=3
        ChannelTaskPO prev = new ChannelTaskPO();
        prev.setTaskSeq(2);
        when(taskMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(prev));
        when(taskMapper.insert(any(ChannelTaskPO.class)))
                .thenThrow(new DuplicateKeyException("seq conflict"))
                .thenReturn(1);

        ChannelTaskPO created = manager.insertTask(ChannelTaskCreateParam.builder()
                .channelType("qq_bot")
                .appId("app1")
                .chatScope("group")
                .externalChatId("grp9")
                .ownerUserId(900L)
                .creatorExternalUid("m_alice")
                .creatorLabel("产品Alice")
                .mode(AgentModeEnum.PPT.getCode())
                .conversationId(501L)
                .title("四六级考试详情指导")
                .status(ChannelTaskStatusEnum.RUNNING.getCode())
                .lastTrunkMsgId(88L)
                .build());

        assertEquals(3, created.getTaskSeq());
        assertEquals(Boolean.FALSE, created.getArchived());
        assertEquals(88L, created.getLastTrunkMsgId());
        verify(taskMapper, times(3)).insert(any(ChannelTaskPO.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void queryRecentActiveTasksAndLookupBySeqOrConversation() {
        ChannelTaskWindowParam window = ChannelTaskWindowParam.of("qq_bot", "app1", "group", "grp9");
        ChannelTaskPO task = new ChannelTaskPO();
        task.setId(21L);
        task.setTaskSeq(1);
        task.setConversationId(501L);
        task.setArchived(Boolean.FALSE);

        when(taskMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(task));
        when(taskMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(task);

        List<ChannelTaskPO> activeList = manager.listRecentActiveTasks(window, 5);
        assertEquals(1, activeList.size());
        assertEquals(1, activeList.get(0).getTaskSeq());

        ChannelTaskPO bySeq = manager.findByWindowAndSeq(window, 1);
        assertNotNull(bySeq);
        assertEquals(501L, bySeq.getConversationId());

        ChannelTaskPO byConv = manager.findByConversationId(501L);
        assertNotNull(byConv);
        assertEquals(21L, byConv.getId());
        verify(taskMapper, times(2)).selectOne(any(LambdaQueryWrapper.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateTaskProgressAndArchiveShouldInvokeMapperUpdateWithExplicitFields() {
        manager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                .taskId(10L)
                .status(ChannelTaskStatusEnum.PUBLISHED.getCode())
                .title("咖啡活动报名页")
                .latestSummary("v1 已发布")
                .publicUrl("https://www.epsilon.beauty/sites/900/15/")
                .lastTrunkMsgId(95L)
                .build());

        ArgumentCaptor<LambdaUpdateWrapper<ChannelTaskPO>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(taskMapper, times(1)).update(isNull(), updateCaptor.capture());
        String progressSqlSet = updateCaptor.getValue().getSqlSet();
        assertNotNull(progressSqlSet);
        assertTrue(progressSqlSet.contains("status"));
        assertTrue(progressSqlSet.contains("public_url"));
        assertTrue(progressSqlSet.contains("last_trunk_msg_id"));
        assertTrue(progressSqlSet.contains("updated_at"));

        manager.archiveWindowTasks(ChannelTaskWindowParam.of("qq_bot", "app1", "group", "grp9"));
        ArgumentCaptor<LambdaUpdateWrapper<ChannelTaskPO>> archiveCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(taskMapper, times(2)).update(isNull(), archiveCaptor.capture());
        String archiveSqlSet = archiveCaptor.getValue().getSqlSet();
        assertNotNull(archiveSqlSet);
        assertTrue(archiveSqlSet.contains("archived"));
        assertTrue(archiveSqlSet.contains("updated_at"));
    }
}
