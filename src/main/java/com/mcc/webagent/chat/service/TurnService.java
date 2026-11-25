package com.mcc.webagent.chat.service;

import com.mcc.webagent.chat.dto.SubmitTurnDTO;
import com.mcc.webagent.chat.vo.StopTurnVO;
import com.mcc.webagent.chat.vo.SubmitTurnVO;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 轮次生命周期编排服务接口：解耦提交、SSE 断线续传订阅与协作式中断停止。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface TurnService {

    /**
     * 提交新一轮对话并在 100ms 内返回 {@code turnId}，后台线程池异步执行推理与构建。
     *
     * @param userId  当前用户 ID
     * @param request 提交轮次 DTO
     * @return 轮次受理结果 VO
     */
    SubmitTurnVO submitTurn(Long userId, SubmitTurnDTO request);

    /**
     * 订阅指定轮次的 9 帧 SSE 事件流，支持 {@code Last-Event-ID} 与 {@code ?after=} 断点续传。
     *
     * @param userId            当前用户 ID
     * @param turnId            轮次 ID
     * @param lastEventIdHeader 请求头 Last-Event-ID（可选）
     * @param afterQuery        查询参数 after（可选）
     * @return SseEmitter 异步流对象
     */
    SseEmitter subscribeEvents(Long userId, Long turnId, String lastEventIdHeader, String afterQuery);

    /**
     * 中断运行中的轮次（同步中断主 Agent 与 Runtime B）并立即释放同会话并发锁；
     * 已终态轮次保持原状态不覆盖。
     *
     * @param userId 当前用户 ID
     * @param turnId 轮次 ID
     * @return 停止结果 VO
     */
    StopTurnVO stopTurn(Long userId, Long turnId);
}
