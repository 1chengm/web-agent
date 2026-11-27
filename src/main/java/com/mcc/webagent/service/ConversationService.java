package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.param.ConversationPageParam;
import com.mcc.webagent.model.param.MessageQueryParam;
import com.mcc.webagent.model.request.CreateConversationRequest;
import com.mcc.webagent.model.request.ForkConversationRequest;
import com.mcc.webagent.model.vo.ConversationDetailVO;
import com.mcc.webagent.model.vo.ConversationListVO;
import com.mcc.webagent.model.vo.ConversationVO;
import com.mcc.webagent.model.vo.MessageListVO;

/**
 * 会话管理、消息分页与跨模式派生服务接口。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface ConversationService {

    ConversationVO createConversation(Long userId, CreateConversationRequest request);

    ConversationListVO listConversations(ConversationPageParam param);

    ConversationDetailVO getConversationDetail(Long userId, Long conversationId);

    MessageListVO getMessages(MessageQueryParam param);

    ConversationVO forkConversation(Long userId, Long sourceConversationId, ForkConversationRequest request);

    void deleteConversation(Long userId, Long conversationId);

    ConversationDTO requireOwnedConversation(Long userId, Long conversationId);
}
