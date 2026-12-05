package com.mcc.webagent.model.dto;

/**
 * 反向 {@code /bind} 绑定码消费结果传输对象。
 *
 * @param userId               绑定成功的目标 Epsilon 用户 ID
 * @param nickname             目标 Epsilon 用户昵称
 * @param switchedFromPrevious 是否由原先绑定的其他 Epsilon 账号切换而来
 * @author web-agent
 * @since 2026-12-05
 */
public record ChannelBindConsumeResultDTO(
        Long userId,
        String nickname,
        boolean switchedFromPrevious) {
}
