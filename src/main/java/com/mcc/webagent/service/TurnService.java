package com.mcc.webagent.service;

import com.mcc.webagent.model.param.InternalSubmitTurnParam;
import com.mcc.webagent.model.request.EditLastTurnRequest;
import com.mcc.webagent.model.request.SubmitTurnRequest;
import com.mcc.webagent.model.vo.StopTurnVO;
import com.mcc.webagent.model.vo.SubmitTurnVO;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 轮次生命周期编排服务接口：解耦提交、内部渠道提交与回调、编辑最后一轮重答、SSE 断线续传订阅与协作式中断停止。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface TurnService {

    SubmitTurnVO submitTurn(Long userId, SubmitTurnRequest request);

    /**
     * 供内部 IM 入站编排服务提交对话轮次，并支持透传模型 {@code promptPrefix}、可选 {@code sender} 元数据块与终态回调。
     */
    SubmitTurnVO submitInternalTurn(InternalSubmitTurnParam param);

    SubmitTurnVO editLastTurn(Long userId, EditLastTurnRequest request);

    SseEmitter subscribeEvents(Long userId, Long turnId, String lastEventIdHeader, String afterQuery);

    StopTurnVO stopTurn(Long userId, Long turnId);

    /**
     * 按会话 ID 中断当前处于 {@code RUNNING} 状态的活跃轮次（释放沙箱锁与容器）；无活跃轮次返回 {@code false}。
     */
    boolean stopActiveTurnByConversation(Long userId, Long conversationId);
}
