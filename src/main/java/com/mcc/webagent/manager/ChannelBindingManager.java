package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.mapper.ChannelConversationBindingMapper;
import com.mcc.webagent.mapper.ChannelUserIdentityMapper;
import com.mcc.webagent.model.param.ChannelBindUpsertParam;
import com.mcc.webagent.model.param.ChannelChatBindingParam;
import com.mcc.webagent.model.param.ChannelIdentityQueryParam;
import com.mcc.webagent.model.po.ChannelConversationBindingPO;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;

/**
 * IM 渠道外部身份绑定与聊天窗口活跃会话指针聚合 Manager：
 * 通过 {@link #buildIdentityQueryWrapper} 与 {@link #buildChatBindingQueryWrapper} 统一收敛查询条件，
 * 局部更新依托 MyBatis-Plus 实体 patch 自动忽略 {@code null} 字段（仅显式置空字段使用 {@code set(..., null)}）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class ChannelBindingManager {

    private final ChannelUserIdentityMapper identityMapper;

    private final ChannelConversationBindingMapper chatBindingMapper;

    /**
     * 按完整外部身份五元组精准查询当前有效绑定记录。
     */
    public ChannelUserIdentityPO findActiveIdentity(ChannelIdentityQueryParam param) {
        if (param == null
                || !StringUtils.hasText(param.getChannelType())
                || !StringUtils.hasText(param.getIdentityScope())
                || !StringUtils.hasText(param.getExternalUserId())) {
            return null;
        }
        return identityMapper.selectOne(buildIdentityQueryWrapper(null, null, param, true, false));
    }

    /**
     * 群聊场景下解析发送者的有效绑定身份：
     * {@code FEISHU} 查 {@code UNIFIED}；{@code QQ_BOT} 优先查 {@code GROUP_MEMBER}，未命中回退 {@code DM}。
     */
    public ChannelUserIdentityPO findActiveIdentityForGroup(ChannelIdentityQueryParam param) {
        if (param == null
                || !StringUtils.hasText(param.getChannelType())
                || !StringUtils.hasText(param.getExternalUserId())) {
            return null;
        }
        ChannelTypeEnum channelType = ChannelTypeEnum.fromCode(param.getChannelType()).orElse(null);
        String channelCode = channelType != null ? channelType.getCode() : param.getChannelType();
        String appId = normalizeKeyPart(param.getAppId());

        if (channelType == ChannelTypeEnum.QQ_BOT) {
            ChannelUserIdentityPO groupMember = findActiveIdentity(ChannelIdentityQueryParam.builder()
                    .channelType(channelCode)
                    .appId(appId)
                    .identityScope(ChannelIdentityScopeEnum.GROUP_MEMBER.getCode())
                    .externalGroupId(normalizeKeyPart(param.getExternalGroupId()))
                    .externalUserId(param.getExternalUserId())
                    .build());
            if (groupMember != null) {
                return groupMember;
            }
            return findActiveIdentity(ChannelIdentityQueryParam.builder()
                    .channelType(channelCode)
                    .appId(appId)
                    .identityScope(ChannelIdentityScopeEnum.DM.getCode())
                    .externalGroupId("")
                    .externalUserId(param.getExternalUserId())
                    .build());
        }

        return findActiveIdentity(ChannelIdentityQueryParam.builder()
                .channelType(channelCode)
                .appId(appId)
                .identityScope(ChannelIdentityScopeEnum.UNIFIED.getCode())
                .externalGroupId("")
                .externalUserId(param.getExternalUserId())
                .build());
    }

    /**
     * 按 Epsilon 用户 ID 与渠道作用域查询该用户当前有效绑定记录（用于换绑时检测同 scope 旧绑定）。
     */
    public ChannelUserIdentityPO findActiveIdentityByUserAndScope(Long userId, ChannelIdentityQueryParam param) {
        if (userId == null
                || param == null
                || !StringUtils.hasText(param.getChannelType())
                || !StringUtils.hasText(param.getIdentityScope())) {
            return null;
        }
        return identityMapper.selectOne(buildIdentityQueryWrapper(null, userId, param, true, false));
    }

    /**
     * 查询指定用户当前全部有效的 IM 渠道绑定列表（按创建时间正序）。
     */
    public List<ChannelUserIdentityPO> listActiveIdentitiesByUserId(Long userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        List<ChannelUserIdentityPO> list = identityMapper.selectList(
                buildIdentityQueryWrapper(null, userId, null, false, true));
        return list != null ? list : Collections.emptyList();
    }

    /**
     * 按绑定记录主键与所属用户 ID 查询单条有效绑定记录。
     */
    public ChannelUserIdentityPO findActiveIdentityById(Long id, Long userId) {
        if (id == null || userId == null) {
            return null;
        }
        return identityMapper.selectOne(buildIdentityQueryWrapper(id, userId, null, false, false));
    }

    /**
     * 插入新的 IM 渠道外部身份绑定记录。
     */
    public ChannelUserIdentityPO insertIdentity(ChannelBindUpsertParam param) {
        OffsetDateTime now = OffsetDateTime.now();
        ChannelUserIdentityPO po = BeanCopyUtils.copy(param, ChannelUserIdentityPO::new);
        po.setAppId(normalizeKeyPart(po.getAppId()));
        po.setExternalGroupId(normalizeKeyPart(po.getExternalGroupId()));
        po.setDeleteFlag(ChatConstant.DELETE_FLAG_ACTIVE);
        po.setLastActiveAt(now);
        po.setCreatedAt(now);
        po.setUpdatedAt(now);
        identityMapper.insert(po);
        return po;
    }

    /**
     * 刷新已存在绑定记录的外部昵称、unionId 与最近活跃时间（实体 patch 自动忽略 {@code null} 字段）。
     */
    public void updateIdentityMetadata(Long identityId, ChannelBindUpsertParam param) {
        if (identityId == null || param == null) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now();
        ChannelUserIdentityPO patch = new ChannelUserIdentityPO();
        patch.setLastActiveAt(now);
        patch.setUpdatedAt(now);
        if (StringUtils.hasText(param.getExternalNickname())) {
            patch.setExternalNickname(param.getExternalNickname().trim());
        }
        if (StringUtils.hasText(param.getUnionId())) {
            patch.setUnionId(param.getUnionId().trim());
        }
        identityMapper.update(patch, Wrappers.<ChannelUserIdentityPO>lambdaUpdate()
                .eq(ChannelUserIdentityPO::getId, identityId));
    }

    /**
     * 逻辑删除 IM 渠道外部身份绑定记录（显式更新 {@code deleteFlag} 与 {@code updatedAt}）。
     */
    public void deleteIdentity(Long identityId) {
        if (identityId == null) {
            return;
        }
        ChannelUserIdentityPO patch = new ChannelUserIdentityPO();
        patch.setDeleteFlag(ChatConstant.DELETE_FLAG_DELETED);
        patch.setUpdatedAt(OffsetDateTime.now());
        identityMapper.update(patch, Wrappers.<ChannelUserIdentityPO>lambdaUpdate()
                .eq(ChannelUserIdentityPO::getId, identityId));
    }

    /**
     * 按聊天窗口四元组查询当前活跃会话指针记录。
     */
    public ChannelConversationBindingPO findChatBinding(ChannelChatBindingParam param) {
        if (param == null
                || !StringUtils.hasText(param.getChannelType())
                || !StringUtils.hasText(param.getChatScope())
                || !StringUtils.hasText(param.getExternalChatId())) {
            return null;
        }
        return chatBindingMapper.selectOne(buildChatBindingQueryWrapper(param, param.getChatScope()));
    }

    /**
     * 写入或更新 IM 聊天窗口的常驻主干 {@code CHAT} 会话指针（仅维护 {@code trunkConversationId}）。
     */
    public ChannelConversationBindingPO upsertTrunkBinding(ChannelChatBindingParam param) {
        Long trunkConvId = param.getTrunkConversationId();
        ChannelConversationBindingPO existing = findChatBinding(param);
        OffsetDateTime now = OffsetDateTime.now();
        if (existing != null) {
            updateTrunkBindingRow(existing, param.getOwnerUserId(), trunkConvId, now);
            return existing;
        }

        ChannelConversationBindingPO created = BeanCopyUtils.copy(param, ChannelConversationBindingPO::new);
        created.setAppId(normalizeKeyPart(created.getAppId()));
        created.setTrunkConversationId(trunkConvId);
        created.setCreatedAt(now);
        created.setUpdatedAt(now);
        try {
            chatBindingMapper.insert(created);
            return created;
        } catch (DuplicateKeyException e) {
            ChannelConversationBindingPO concurrent = findChatBinding(param);
            if (concurrent == null) {
                throw e;
            }
            updateTrunkBindingRow(concurrent, param.getOwnerUserId(), trunkConvId, OffsetDateTime.now());
            return concurrent;
        }
    }

    /**
     * 清空指定聊天窗口绑定的常驻主干会话 ID（显式置 {@code null} 需走 {@code set(..., null)}）。
     */
    public void clearTrunkConversation(Long bindingId) {
        if (bindingId == null) {
            return;
        }
        chatBindingMapper.update(null, Wrappers.<ChannelConversationBindingPO>lambdaUpdate()
                .eq(ChannelConversationBindingPO::getId, bindingId)
                .set(ChannelConversationBindingPO::getTrunkConversationId, null)
                .set(ChannelConversationBindingPO::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 物理删除指定外部用户的私聊（DM）会话指针行，杜绝换绑或解绑后残留旧 {@code owner_user_id}。
     */
    public void deleteDmChatBinding(ChannelChatBindingParam param) {
        if (param == null
                || !StringUtils.hasText(param.getChannelType())
                || !StringUtils.hasText(param.getExternalChatId())) {
            return;
        }
        chatBindingMapper.delete(buildChatBindingQueryWrapper(param, ChannelChatScopeEnum.DM.getCode()));
    }

    // ======================== 统一 Query Wrapper 构建器 ========================

    private LambdaQueryWrapper<ChannelUserIdentityPO> buildIdentityQueryWrapper(
            Long id, Long userId, ChannelIdentityQueryParam q, boolean includeScopeKeys, boolean orderByCreatedAsc) {
        return Wrappers.<ChannelUserIdentityPO>lambdaQuery()
                .eq(id != null, ChannelUserIdentityPO::getId, id)
                .eq(userId != null, ChannelUserIdentityPO::getUserId, userId)
                .eq(q != null && StringUtils.hasText(q.getChannelType()),
                        ChannelUserIdentityPO::getChannelType, q != null ? q.getChannelType() : null)
                .eq(includeScopeKeys && q != null,
                        ChannelUserIdentityPO::getAppId, q != null ? normalizeKeyPart(q.getAppId()) : null)
                .eq(q != null && StringUtils.hasText(q.getIdentityScope()),
                        ChannelUserIdentityPO::getIdentityScope, q != null ? q.getIdentityScope() : null)
                .eq(includeScopeKeys && q != null,
                        ChannelUserIdentityPO::getExternalGroupId, q != null ? normalizeKeyPart(q.getExternalGroupId()) : null)
                .eq(q != null && StringUtils.hasText(q.getExternalUserId()),
                        ChannelUserIdentityPO::getExternalUserId, q != null ? q.getExternalUserId() : null)
                .orderByAsc(orderByCreatedAsc, ChannelUserIdentityPO::getCreatedAt, ChannelUserIdentityPO::getId);
    }

    private LambdaQueryWrapper<ChannelConversationBindingPO> buildChatBindingQueryWrapper(
            ChannelChatBindingParam param, String chatScope) {
        return Wrappers.<ChannelConversationBindingPO>lambdaQuery()
                .eq(ChannelConversationBindingPO::getChannelType, param.getChannelType())
                .eq(ChannelConversationBindingPO::getAppId, normalizeKeyPart(param.getAppId()))
                .eq(ChannelConversationBindingPO::getChatScope, chatScope)
                .eq(ChannelConversationBindingPO::getExternalChatId, param.getExternalChatId());
    }

    private void updateTrunkBindingRow(
            ChannelConversationBindingPO target,
            Long ownerUserId,
            Long trunkConversationId,
            OffsetDateTime updatedAt) {
        ChannelConversationBindingPO patch = new ChannelConversationBindingPO();
        patch.setOwnerUserId(ownerUserId);
        patch.setTrunkConversationId(trunkConversationId);
        patch.setUpdatedAt(updatedAt);
        chatBindingMapper.update(patch, Wrappers.<ChannelConversationBindingPO>lambdaUpdate()
                .eq(ChannelConversationBindingPO::getId, target.getId()));
        target.setOwnerUserId(ownerUserId);
        target.setTrunkConversationId(trunkConversationId);
        target.setUpdatedAt(updatedAt);
    }

    private static String normalizeKeyPart(String raw) {
        return raw != null ? raw.trim() : "";
    }
}
