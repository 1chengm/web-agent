package com.mcc.webagent.model.dto;

import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 统一标准化 IM 渠道入站消息 DTO（由各渠道长连接网关解析后交由 {@code ChannelIngressService} 编排）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelInboundMessageDTO {

    /**
     * 来源 IM 渠道类型（{@link ChannelTypeEnum#FEISHU} / {@link ChannelTypeEnum#QQ_BOT} 等）。
     */
    private ChannelTypeEnum channelType;

    /**
     * 机器人应用 ID（飞书 app_id / QQ app_id）。
     */
    private String appId;

    /**
     * 会话场景作用域（{@link ChannelChatScopeEnum#DM} / {@link ChannelChatScopeEnum#GROUP}）。
     */
    private ChannelChatScopeEnum chatScope;

    /**
     * 平台事件唯一 ID（用于 Redis {@code SETNX} 幂等去重）。
     */
    private String eventId;

    /**
     * 平台消息唯一 ID（用于被动回复锚点，如飞书 {@code message_id} / QQ {@code msg_id}）。
     */
    private String messageId;

    /**
     * 外部出站目标聊天窗口 ID（飞书为 {@code chat_id}，QQ 私聊为 {@code user_openid}、群聊为 {@code group_openid}）。
     */
    private String externalChatId;

    /**
     * 外部群组 ID（群聊必填，私聊为空串 {@code ""}）。
     */
    private String externalGroupId;

    /**
     * 外部发送者用户 ID（飞书 {@code open_id} / QQ {@code user_openid} 或 {@code member_openid}）。
     */
    private String externalUserId;

    /**
     * 跨应用统一标识（可选，飞书 {@code union_id} / QQ {@code union_openid}）。
     */
    private String unionId;

    /**
     * 事件体附带的发送者昵称（可选，供群聊 3 级 {@code speakerLabel} 第 2 级降级使用）。
     */
    private String externalNickname;

    /**
     * 已清洗机器人 {@code @} 占位并去除首尾空白的纯文本消息内容。
     */
    @Builder.Default
    private String textContent = "";

    /**
     * 标识该条消息是否为当前版本暂不支持的非文本类型（图片/语音/卡片等）。
     */
    private boolean unsupportedMessageType;

    /**
     * 原始平台消息类型名称（用于日志排查，如 {@code text} / {@code image} / {@code file}）。
     */
    private String rawMessageType;

    /**
     * 随消息携带的入站文件/图片附件元数据列表（默认空列表，非 null）。
     */
    @Builder.Default
    private List<ChannelInboundAttachmentDTO> attachments = List.of();

    /**
     * 当前消息在平台侧的引用定位键（可选；飞书为 {@code message_id}，QQ 为 {@code message_scene.ext} 中的 {@code msg_idx}）。
     */
    private String messageRefKey;

    /**
     * 被引用父消息在平台侧的引用定位键（可选；飞书为 {@code parent_id}，QQ 为 {@code message_scene.ext} 中的 {@code ref_msg_idx}）。
     */
    private String quotedMessageRefKey;

    /**
     * 解析用于 {@code channel_conversation_binding} 指针表及窗口串行锁的规范窗口标识：
     * 私聊统一使用 {@code externalUserId}（与换绑/解绑清理 DM 指针严格一致），群聊使用 {@code externalGroupId}。
     */
    public String resolveBindingChatId() {
        if (chatScope == ChannelChatScopeEnum.GROUP) {
            if (externalGroupId != null && !externalGroupId.isBlank()) {
                return externalGroupId.trim();
            }
            return externalChatId != null ? externalChatId.trim() : "";
        }
        if (externalUserId != null && !externalUserId.isBlank()) {
            return externalUserId.trim();
        }
        return externalChatId != null ? externalChatId.trim() : "";
    }
}
