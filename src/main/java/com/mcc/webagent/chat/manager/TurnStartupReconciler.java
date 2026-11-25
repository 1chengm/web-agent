package com.mcc.webagent.chat.manager;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.chat.entity.ChatTurnDO;
import com.mcc.webagent.chat.mapper.ChatTurnMapper;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;

/**
 * 轮次启动自愈清理器：进程非正常退出（重启、崩溃、被强杀）时，内存中的
 * {@code ActiveTurnState} 随之丢失，数据库里会残留 {@code RUNNING} 状态的轮次，
 * 导致会话被判定为"已有运行中的轮次"而无法再次提交。
 * <p>
 * 应用启动完成后统一把这些孤儿轮次收敛为 {@code ERROR}（原因标记为进程重启），
 * 因为进程重启后不存在任何仍在执行的构建任务。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Component
public class TurnStartupReconciler {

    private static final Logger logger = LoggerFactory.getLogger(TurnStartupReconciler.class);

    /**
     * 进程重启导致轮次中断时的错误码。
     */
    private static final String RESTART_ERROR_CODE = "PROCESS_RESTART";

    private final ObjectProvider<ChatTurnMapper> chatTurnMapperProvider;

    public TurnStartupReconciler(ObjectProvider<ChatTurnMapper> chatTurnMapperProvider) {
        this.chatTurnMapperProvider = chatTurnMapperProvider;
    }

    /**
     * 应用就绪后收敛上一次进程遗留的运行中轮次。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void reconcileOrphanTurns() {
        ChatTurnMapper chatTurnMapper = chatTurnMapperProvider.getIfAvailable();
        if (chatTurnMapper == null) {
            return;
        }
        try {
            int updated = chatTurnMapper.update(null, new LambdaUpdateWrapper<ChatTurnDO>()
                    .eq(ChatTurnDO::getStatus, TurnStatusEnum.RUNNING.getCode())
                    .set(ChatTurnDO::getStatus, TurnStatusEnum.ERROR.getCode())
                    .set(ChatTurnDO::getErrorCode, RESTART_ERROR_CODE)
                    .set(ChatTurnDO::getFinishedAt, OffsetDateTime.now()));
            if (updated > 0) {
                logger.warn("已将 {} 个因进程重启而中断的轮次收敛为 ERROR", updated);
            }
        } catch (Exception e) {
            logger.warn("启动自愈清理孤儿轮次失败：{}", e.getMessage());
        }
    }
}