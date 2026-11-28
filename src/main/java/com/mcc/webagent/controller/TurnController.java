package com.mcc.webagent.controller;

import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.model.request.EditLastTurnRequest;
import com.mcc.webagent.model.request.SubmitTurnRequest;
import com.mcc.webagent.model.vo.StopTurnVO;
import com.mcc.webagent.model.vo.SubmitTurnVO;
import com.mcc.webagent.service.TurnService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 轮次提交、SSE 事件流订阅与停止中断 REST 控制器。
 *
 * @author mcc
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/chat/turns")
@RequiredArgsConstructor
public class TurnController {

    private final TurnService turnService;

    @PostMapping
    public Result<SubmitTurnVO> submitTurn(@RequestBody(required = false) SubmitTurnRequest request) {
        return Result.ok(turnService.submitTurn(UserContextUtils.requireUserId(), request));
    }

    @PostMapping("/edit-last")
    public Result<SubmitTurnVO> editLastTurn(@RequestBody(required = false) EditLastTurnRequest request) {
        return Result.ok(turnService.editLastTurn(UserContextUtils.requireUserId(), request));
    }

    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(
            @PathVariable Long id,
            @RequestHeader(value = HttpHeaderConstant.LAST_EVENT_ID, required = false) String lastEventId,
            @RequestParam(value = "after", required = false) String after,
            HttpServletResponse response) {
        Long userId = UserContextUtils.requireUserId();
        SseEmitter emitter = turnService.subscribeEvents(userId, id, lastEventId, after);
        response.setHeader(HttpHeaderConstant.X_ACCEL_BUFFERING, HttpHeaderConstant.X_ACCEL_BUFFERING_NO);
        response.setHeader(HttpHeaders.CACHE_CONTROL, HttpHeaderConstant.NO_CACHE_HEADER_VALUE);
        return emitter;
    }

    @PostMapping("/{id}/stop")
    public Result<StopTurnVO> stopTurn(@PathVariable Long id) {
        return Result.ok(turnService.stopTurn(UserContextUtils.requireUserId(), id));
    }
}
