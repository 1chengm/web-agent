package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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
 * 严格遵循单向分层（严禁依赖 Service）、标准 CRUD 命名（{@code find*} / {@code list*} / {@code insert*} / {@code update*} / {@code delete*}）
 * 及逻辑删除显式更新 {@code updatedAt} 规约。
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
        return identityMapper.selectOne(new LambdaQueryWrapper<ChannelUserIdentityPO>()
                .eq(ChannelUserIdentityPO::getChannelType, param.getChannelType())
                .eq(ChannelUserIdentityPO::getAppId, normalizeKeyPart(param.getAppId()))
                .eq(ChannelUserIdentityPO::getIdentityScope, param.getIdentityScope())
                .eq(ChannelUserIdentityPO::getExternalGroupId, normalizeKeyPart(param.getExternalGroupId()))
                .eq(ChannelUserIdentityPO::getExternalUserId, param.getExternalUserId()));
    }

    /**
     * 群聊场景下解析发送者的有效绑定身份：
     * <ul>
     *   <li>{@code FEISHU} / 统一身份渠道：直接查 {@code (UNIFIED, "", externalUserId)}；</li>
     *   <li>{@code QQ_BOT}：优先查 {@code (GROUP_MEMBER, externalGroupId, externalUserId)}，未命中时回退 {@code (DM, "", externalUserId)}。</li>
     * </ul>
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
        return identityMapper.selectOne(new LambdaQueryWrapper<ChannelUserIdentityPO>()
                .eq(ChannelUserIdentityPO::getUserId, userId)
                .eq(ChannelUserIdentityPO::getChannelType, param.getChannelType())
                .eq(ChannelUserIdentityPO::getAppId, normalizeKeyPart(param.getAppId()))
                .eq(ChannelUserIdentityPO::getIdentityScope, param.getIdentityScope())
                .eq(ChannelUserIdentityPO::getExternalGroupId, normalizeKeyPart(param.getExternalGroupId())));
    }

    /**
     * 查询指定用户当前全部有效的 IM 渠道绑定列表（按创建时间正序）。
     */
    public List<ChannelUserIdentityPO> listActiveIdentitiesByUserId(Long userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        List<ChannelUserIdentityPO> list = identityMapper.selectList(
                new LambdaQueryWrapper<ChannelUserIdentityPO>()
                        .eq(ChannelUserIdentityPO::getUserId, userId)
                        .orderByAsc(ChannelUserIdentityPO::getCreatedAt)
                        .orderByAsc(ChannelUserIdentityPO::getId));
        return list != null ? list : Collections.emptyList();
    }

    /**
     * 按绑定记录主键与所属用户 ID 查询单条有效绑定记录。
     */
    public ChannelUserIdentityPO findActiveIdentityById(Long id, Long userId) {
        if (id == null || userId == null) {
            return null;
        }
        return identityMapper.selectOne(new LambdaQueryWrapper<ChannelUserIdentityPO>()
                .eq(ChannelUserIdentityPO::getId, id)
                .eq(ChannelUserIdentityPO::getUserId, userId));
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
     * 刷新已存在绑定记录的外部昵称、unionId 与最近活跃时间。
     */
    public void updateIdentityMetadata(Long identityId, ChannelBindUpsertParam param) {
        if (identityId == null || param == null) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now();
        LambdaUpdateWrapper<ChannelUserIdentityPO> wrapper = new LambdaUpdateWrapper<ChannelUserIdentityPO>()
                .eq(ChannelUserIdentityPO::getId, identityId)
                .set(ChannelUserIdentityPO::getLastActiveAt, now)
                .set(ChannelUserIdentityPO::getUpdatedAt, now);
        if (StringUtils.hasText(param.getExternalNickname())) {
            wrapper.set(ChannelUserIdentityPO::getExternalNickname, param.getExternalNickname().trim());
        }
        if (StringUtils.hasText(param.getUnionId())) {
            wrapper.set(ChannelUserIdentityPO::getUnionId, param.getUnionId().trim());
        }
        identityMapper.update(null, wrapper);
    }

    /**
     * 逻辑删除 IM 渠道外部身份绑定记录（显式更新 {@code deleteFlag} 与 {@code updatedAt}）。
     */
    public void deleteIdentity(Long identityId) {
        if (identityId == null) {
            return;
        }
        identityMapper.update(null, new LambdaUpdateWrapper<ChannelUserIdentityPO>()
                .eq(ChannelUserIdentityPO::getId, identityId)
                .set(ChannelUserIdentityPO::getDeleteFlag, ChatConstant.DELETE_FLAG_DELETED)
                .set(ChannelUserIdentityPO::getUpdatedAt, OffsetDateTime.now()));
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
        return chatBindingMapper.selectOne(new LambdaQueryWrapper<ChannelConversationBindingPO>()
                .eq(ChannelConversationBindingPO::getChannelType, param.getChannelType())
                .eq(ChannelConversationBindingPO::getAppId, normalizeKeyPart(param.getAppId()))
                .eq(ChannelConversationBindingPO::getChatScope, param.getChatScope())
                .eq(ChannelConversationBindingPO::getExternalChatId, param.getExternalChatId()));
    }

    /**
     * 写入或更新 IM 聊天窗口的活跃会话指针（更新时同步刷新 {@code ownerUserId} 与 {@code activeConversationId}）。
     */
    public ChannelConversationBindingPO upsertChatBinding(ChannelChatBindingParam param) {
        ChannelConversationBindingPO existing = findChatBinding(param);
        OffsetDateTime now = OffsetDateTime.now();
        if (existing != null) {
            updateChatBindingRow(existing, param, now);
            return existing;
        }

        ChannelConversationBindingPO created = BeanCopyUtils.copy(param, ChannelConversationBindingPO::new);
        created.setAppId(normalizeKeyPart(created.getAppId()));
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
            updateChatBindingRow(concurrent, param, OffsetDateTime.now());
            return concurrent;
        }
    }

    /**
     * 写入或更新 IM 聊天窗口的常驻主干 {@code CHAT} 会话指针（同步回写 {@code trunkConversationId} 与
     * {@code activeConversationId} 保持旧字段向后兼容）。
     */
    public ChannelConversationBindingPO upsertTrunkBinding(ChannelChatBindingParam param) {
        Long trunkConvId = param.getTrunkConversationId() != null
                ? param.getTrunkConversationId()
                : param.getActiveConversationId();
        ChannelConversationBindingPO existing = findChatBinding(param);
        OffsetDateTime now = OffsetDateTime.now();
        if (existing != null) {
            updateTrunkBindingRow(existing, param.getOwnerUserId(), trunkConvId, now);
            return existing;
        }

        ChannelConversationBindingPO created = BeanCopyUtils.copy(param, ChannelConversationBindingPO::new);
        created.setAppId(normalizeKeyPart(created.getAppId()));
        created.setTrunkConversationId(trunkConvId);
        created.setActiveConversationId(trunkConvId);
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
     * 清空指定聊天窗口绑定的活跃会话 ID（用于 {@code /new} 或 Web 软删会话后的悬挂指针自愈）。
     */
    public void clearActiveConversation(Long bindingId) {
        if (bindingId == null) {
            return;
        }
        chatBindingMapper.update(null, new LambdaUpdateWrapper<ChannelConversationBindingPO>()
                .eq(ChannelConversationBindingPO::getId, bindingId)
                .set(ChannelConversationBindingPO::getActiveConversationId, null)
                .set(ChannelConversationBindingPO::getUpdatedAt, OffsetDateTime.now()));
    }

    /**
     * 同时清空指定聊天窗口绑定的常驻主干会话 ID 与旧活跃会话 ID（用于 {@code /new} 彻底重置及主干 404 自愈）。
     */
    public void clearTrunkConversation(Long bindingId) {
        if (bindingId == null) {
            return;
        }
        chatBindingMapper.update(null, new LambdaUpdateWrapper<ChannelConversationBindingPO>()
                .eq(ChannelConversationBindingPO::getId, bindingId)
                .set(ChannelConversationBindingPO::getTrunkConversationId, null)
                .set(ChannelConversationBindingPO::getActiveConversationId, null)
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
        chatBindingMapper.delete(new LambdaQueryWrapper<ChannelConversationBindingPO>()
                .eq(ChannelConversationBindingPO::getChannelType, param.getChannelType())
                .eq(ChannelConversationBindingPO::getAppId, normalizeKeyPart(param.getAppId()))
                .eq(ChannelConversationBindingPO::getChatScope, ChannelChatScopeEnum.DM.getCode())
                .eq(ChannelConversationBindingPO::getExternalChatId, param.getExternalChatId()));
    }

    private void updateChatBindingRow(
            ChannelConversationBindingPO target,
            ChannelChatBindingParam param,
            OffsetDateTime updatedAt) {
        LambdaUpdateWrapper<ChannelConversationBindingPO> wrapper =
                new LambdaUpdateWrapper<ChannelConversationBindingPO>()
                        .eq(ChannelConversationBindingPO::getId, target.getId())
                        .set(ChannelConversationBindingPO::getOwnerUserId, param.getOwnerUserId())
                        .set(ChannelConversationBindingPO::getActiveConversationId, param.getActiveConversationId())
                        .set(ChannelConversationBindingPO::getUpdatedAt, updatedAt);
        if (param.getTrunkConversationId() != null) {
            wrapper.set(ChannelConversationBindingPO::getTrunkConversationId, param.getTrunkConversationId());
            target.setTrunkConversationId(param.getTrunkConversationId());
        }
        chatBindingMapper.update(null, wrapper);
        target.setOwnerUserId(param.getOwnerUserId());
        target.setActiveConversationId(param.getActiveConversationId());
        target.setUpdatedAt(updatedAt);
    }

    private void updateTrunkBindingRow(
            ChannelConversationBindingPO target,
            Long ownerUserId,
            Long trunkConversationId,
            OffsetDateTime updatedAt) {
        chatBindingMapper.update(null, new LambdaUpdateWrapper<ChannelConversationBindingPO>()
                .eq(ChannelConversationBindingPO::getId, target.getId())
                .set(ChannelConversationBindingPO::getOwnerUserId, ownerUserId)
                .set(ChannelConversationBindingPO::getTrunkConversationId, trunkConversationId)
                .set(ChannelConversationBindingPO::getActiveConversationId, trunkConversationId)
                .set(ChannelConversationBindingPO::getUpdatedAt, updatedAt));
        target.setOwnerUserId(ownerUserId);
        target.setTrunkConversationId(trunkConversationId);
        target.setActiveConversationId(trunkConversationId);
        target.setUpdatedAt(updatedAt);
    }

    private static String normalizeKeyPart(String raw) {
        return raw != null ? raw.trim() : "";
    }
}
