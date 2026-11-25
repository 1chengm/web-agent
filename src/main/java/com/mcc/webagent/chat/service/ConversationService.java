package com.mcc.webagent.chat.service;

import com.mcc.webagent.chat.dto.CreateConversationDTO;
import com.mcc.webagent.chat.dto.ForkConversationDTO;
import com.mcc.webagent.chat.entity.ChatConversationDO;
import com.mcc.webagent.chat.vo.ConversationDetailVO;
import com.mcc.webagent.chat.vo.ConversationListVO;
import com.mcc.webagent.chat.vo.ConversationVO;
import com.mcc.webagent.chat.vo.MessageListVO;

/**
 * 会话管理、消息分页与跨模式派生服务接口。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface ConversationService {

    /**
     * 按指定模式创建新会话（{@code web_app} 模式同步绑定独立站点）。
     *
     * @param userId  当前用户 ID
     * @param request 建会话入参 DTO
     * @return 新建会话 VO
     */
    ConversationVO createConversation(Long userId, CreateConversationDTO request);

    /**
     * 分页查询当前用户未删除的会话列表（按最近活跃时间倒序）。
     *
     * @param userId    当前用户 ID
     * @param pageParam 页码（从 1 开始）
     * @param sizeParam 每页条数
     * @return 分页会话列表 VO
     */
    ConversationListVO listConversations(Long userId, Integer pageParam, Integer sizeParam);

    /**
     * 查询会话详情，包含最新画布产物 {@code latestArtifact} 与绑定站点元数据。
     *
     * @param userId         当前用户 ID
     * @param conversationId 会话 ID
     * @return 会话详情 VO
     */
    ConversationDetailVO getConversationDetail(Long userId, Long conversationId);

    /**
     * 按游标倒序拉取历史消息并返回按时间正序排列的列表。
     *
     * @param userId         当前用户 ID
     * @param conversationId 会话 ID
     * @param beforeId       向上翻页锚点消息 ID（可选）
     * @param limitParam     拉取条数上限
     * @return 消息分页 VO
     */
    MessageListVO getMessages(Long userId, Long conversationId, Long beforeId, Integer limitParam);

    /**
     * 基于已有会话一键派生新模式会话，并将前序对话压缩写入 {@code seed_context}。
     *
     * @param userId               当前用户 ID
     * @param sourceConversationId 源会话 ID
     * @param request              派生目标模式 DTO
     * @return 派生后的新会话 VO
     */
    ConversationVO forkConversation(Long userId, Long sourceConversationId, ForkConversationDTO request);

    /**
     * 逻辑删除当前用户归属的指定会话（若存在运行中轮次则拒绝删除并返回 409 冲突）。
     *
     * @param userId         当前用户 ID
     * @param conversationId 会话 ID
     */
    void deleteConversation(Long userId, Long conversationId);

    /**
     * 校验会话存在、未删除且归属当前用户。
     *
     * @param userId         当前用户 ID
     * @param conversationId 会话 ID
     * @return 会话实体 DO
     */
    ChatConversationDO requireOwnedConversation(Long userId, Long conversationId);
}
