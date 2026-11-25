package com.mcc.webagent.chat.controller;

import com.mcc.webagent.auth.AuthenticatedUser;
import com.mcc.webagent.chat.dto.SubmitTurnDTO;
import com.mcc.webagent.chat.service.TurnService;
import com.mcc.webagent.chat.vo.StopTurnVO;
import com.mcc.webagent.chat.vo.SubmitTurnVO;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.constant.HttpHeaderConsts;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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
public class TurnController {

    private final TurnService turnService;

    public TurnController(TurnService turnService) {
        this.turnService = turnService;
    }

    @PostMapping
    public ResponseEntity<SubmitTurnVO> submitTurn(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestBody(required = false) SubmitTurnDTO request) {
        SubmitTurnVO resp = turnService.submitTurn(requireUser(user).id(), request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(resp);
    }

    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long id,
            @RequestHeader(value = HttpHeaderConsts.LAST_EVENT_ID, required = false) String lastEventId,
            @RequestParam(value = "after", required = false) String after,
            HttpServletResponse response) {
        Long userId = requireUser(user).id();
        SseEmitter emitter = turnService.subscribeEvents(userId, id, lastEventId, after);
        response.setHeader(HttpHeaderConsts.X_ACCEL_BUFFERING, HttpHeaderConsts.X_ACCEL_BUFFERING_NO);
        response.setHeader(HttpHeaders.CACHE_CONTROL, HttpHeaderConsts.NO_CACHE_HEADER_VALUE);
        return emitter;
    }

    @PostMapping("/{id}/stop")
    public ResponseEntity<StopTurnVO> stopTurn(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long id) {
        return ResponseEntity.ok(turnService.stopTurn(requireUser(user).id(), id));
    }

    private static AuthenticatedUser requireUser(AuthenticatedUser user) {
        if (user == null) {
            throw ApiException.unauthorized("Unauthorized");
        }
        return user;
    }
}
