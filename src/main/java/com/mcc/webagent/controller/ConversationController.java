package com.mcc.webagent.controller;

import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.model.param.ConversationPageParam;
import com.mcc.webagent.model.param.MessageQueryParam;
import com.mcc.webagent.model.request.CreateConversationRequest;
import com.mcc.webagent.model.request.ForkConversationRequest;
import com.mcc.webagent.model.request.PromoteConversationRequest;
import com.mcc.webagent.model.vo.ConversationDetailVO;
import com.mcc.webagent.model.vo.ConversationListVO;
import com.mcc.webagent.model.vo.ConversationVO;
import com.mcc.webagent.model.vo.MessageListVO;
import com.mcc.webagent.service.ConversationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话管理、详情查询、消息分页与跨模式派生 REST 控制器。
 *
 * @author mcc
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/chat/conversations")
@RequiredArgsConstructor
public class ConversationController {

    private final ConversationService conversationService;

    @PostMapping
    public Result<ConversationVO> create(@RequestBody(required = false) CreateConversationRequest request) {
        return Result.ok(conversationService.createConversation(UserContextUtils.requireUserId(), request));
    }

    @GetMapping
    public Result<ConversationListVO> list(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size) {
        return Result.ok(conversationService.listConversations(
                new ConversationPageParam(UserContextUtils.requireUserId(), page, size)));
    }

    @GetMapping("/{id}")
    public Result<ConversationDetailVO> detail(@PathVariable Long id) {
        return Result.ok(conversationService.getConversationDetail(UserContextUtils.requireUserId(), id));
    }

    @GetMapping("/{id}/messages")
    public Result<MessageListVO> messages(
            @PathVariable Long id,
            @RequestParam(value = "beforeId", required = false) Long beforeId,
            @RequestParam(value = "limit", required = false) Integer limit) {
        return Result.ok(conversationService.getMessages(
                new MessageQueryParam(UserContextUtils.requireUserId(), id, beforeId, limit)));
    }

    @PostMapping("/{id}/fork")
    public Result<ConversationVO> fork(
            @PathVariable Long id,
            @RequestBody(required = false) ForkConversationRequest request) {
        return Result.ok(conversationService.forkConversation(UserContextUtils.requireUserId(), id, request));
    }

    @PostMapping("/{id}/promote")
    public Result<ConversationVO> promote(
            @PathVariable Long id,
            @RequestBody PromoteConversationRequest request) {
        return Result.ok(conversationService.promoteConversation(UserContextUtils.requireUserId(), id, request));
    }

    @PostMapping("/{id}/delete")
    public Result<Void> delete(@PathVariable Long id) {
        conversationService.deleteConversation(UserContextUtils.requireUserId(), id);
        return Result.ok();
    }
}
