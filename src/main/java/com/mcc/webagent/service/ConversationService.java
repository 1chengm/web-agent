package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.param.ConversationPageParam;
import com.mcc.webagent.model.param.CreateChannelConversationParam;
import com.mcc.webagent.model.param.MessageQueryParam;
import com.mcc.webagent.model.request.CreateConversationRequest;
import com.mcc.webagent.model.request.ForkConversationRequest;
import com.mcc.webagent.model.request.PromoteConversationRequest;
import com.mcc.webagent.model.vo.ConversationDetailVO;
import com.mcc.webagent.model.vo.ConversationListVO;
import com.mcc.webagent.model.vo.ConversationVO;
import com.mcc.webagent.model.vo.MessageListVO;

/**
 * 会话管理、消息分页、同模式分支（Fork）与有限定条件的模式升级派生（Promote）服务接口。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface ConversationService {

    ConversationVO createConversation(Long userId, CreateConversationRequest request);

    /**
     * 供内部 IM 渠道入站服务创建携带渠道来源、作用域与双键记忆隔离标识的新会话。
     */
    ConversationDTO createChannelConversation(CreateChannelConversationParam param);

    ConversationListVO listConversations(ConversationPageParam param);

    ConversationDetailVO getConversationDetail(Long userId, Long conversationId);

    MessageListVO getMessages(MessageQueryParam param);

    /**
     * 同模式创建会话分支（{@code chat -> chat} / {@code web_app -> web_app} / {@code ppt -> ppt}）。
     */
    ConversationVO forkConversation(Long userId, Long sourceConversationId, ForkConversationRequest request);

    /**
     * 有条件跨模式升级派生（仅允许 {@code chat -> web_app} 或 {@code chat -> ppt}）。
     */
    ConversationVO promoteConversation(Long userId, Long sourceConversationId, PromoteConversationRequest request);

    void deleteConversation(Long userId, Long conversationId);

    ConversationDTO findOwnedConversation(Long userId, Long conversationId);
}
