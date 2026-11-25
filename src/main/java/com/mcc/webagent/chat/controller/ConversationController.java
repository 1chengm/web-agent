package com.mcc.webagent.chat.controller;

import com.mcc.webagent.auth.AuthenticatedUser;
import com.mcc.webagent.chat.dto.CreateConversationDTO;
import com.mcc.webagent.chat.dto.ForkConversationDTO;
import com.mcc.webagent.chat.service.ConversationService;
import com.mcc.webagent.chat.vo.ConversationDetailVO;
import com.mcc.webagent.chat.vo.ConversationListVO;
import com.mcc.webagent.chat.vo.ConversationVO;
import com.mcc.webagent.chat.vo.MessageListVO;
import com.mcc.webagent.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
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
public class ConversationController {

    private final ConversationService conversationService;

    public ConversationController(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    @PostMapping
    public ResponseEntity<ConversationVO> create(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestBody(required = false) CreateConversationDTO request) {
        ConversationVO view = conversationService.createConversation(requireUser(user).id(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping
    public ResponseEntity<ConversationListVO> list(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size) {
        return ResponseEntity.ok(conversationService.listConversations(requireUser(user).id(), page, size));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ConversationDetailVO> detail(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long id) {
        return ResponseEntity.ok(conversationService.getConversationDetail(requireUser(user).id(), id));
    }

    @GetMapping("/{id}/messages")
    public ResponseEntity<MessageListVO> messages(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long id,
            @RequestParam(value = "beforeId", required = false) Long beforeId,
            @RequestParam(value = "limit", required = false) Integer limit) {
        return ResponseEntity.ok(conversationService.getMessages(requireUser(user).id(), id, beforeId, limit));
    }

    @PostMapping("/{id}/fork")
    public ResponseEntity<ConversationVO> fork(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long id,
            @RequestBody(required = false) ForkConversationDTO request) {
        ConversationVO view = conversationService.forkConversation(requireUser(user).id(), id, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long id) {
        conversationService.deleteConversation(requireUser(user).id(), id);
        return ResponseEntity.noContent().build();
    }

    private static AuthenticatedUser requireUser(AuthenticatedUser user) {
        if (user == null) {
            throw ApiException.unauthorized("Unauthorized");
        }
        return user;
    }
}
