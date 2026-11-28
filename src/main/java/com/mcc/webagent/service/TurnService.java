package com.mcc.webagent.service;

import com.mcc.webagent.model.request.EditLastTurnRequest;
import com.mcc.webagent.model.request.SubmitTurnRequest;
import com.mcc.webagent.model.vo.StopTurnVO;
import com.mcc.webagent.model.vo.SubmitTurnVO;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 轮次生命周期编排服务接口：解耦提交、编辑最后一轮重答、SSE 断线续传订阅与协作式中断停止。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface TurnService {

    SubmitTurnVO submitTurn(Long userId, SubmitTurnRequest request);

    SubmitTurnVO editLastTurn(Long userId, EditLastTurnRequest request);

    SseEmitter subscribeEvents(Long userId, Long turnId, String lastEventIdHeader, String afterQuery);

    StopTurnVO stopTurn(Long userId, Long turnId);
}
